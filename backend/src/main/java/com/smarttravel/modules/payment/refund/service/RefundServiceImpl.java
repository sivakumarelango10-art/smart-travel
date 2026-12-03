package com.smarttravel.modules.payment.refund.service;

import com.smarttravel.common.response.PageResponse;
import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import com.smarttravel.modules.booking.model.Booking;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.notification.dto.NotificationSendRequest;
import com.smarttravel.modules.notification.model.NotificationChannel;
import com.smarttravel.modules.notification.model.NotificationType;
import com.smarttravel.modules.notification.service.NotificationService;
import com.smarttravel.modules.payment.gateway.RazorpayPaymentGateway;
import com.smarttravel.modules.payment.gateway.dto.RazorpayRefundDto;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.refund.dto.RefundEligibilityResponse;
import com.smarttravel.modules.payment.refund.dto.RefundProcessRequest;
import com.smarttravel.modules.payment.refund.dto.RefundResponse;
import com.smarttravel.modules.payment.refund.model.Refund;
import com.smarttravel.modules.payment.refund.model.RefundReason;
import com.smarttravel.modules.payment.refund.model.RefundStatus;
import com.smarttravel.modules.payment.refund.repository.RefundRepository;
import com.smarttravel.modules.payment.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Production-grade implementation of RefundService managing refund execution, idempotency,
 * state machine transitions, and customer communications.
 */
@Service
public class RefundServiceImpl implements RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundServiceImpl.class);
    private static final String CHARACTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RefundRepository refundRepository;
    private final PaymentRepository paymentRepository;
    private final BookingRepository bookingRepository;
    private final RefundEligibilityService refundEligibilityService;
    private final RefundStateMachine refundStateMachine;
    private final RazorpayPaymentGateway razorpayPaymentGateway;
    private final NotificationService notificationService;

    public RefundServiceImpl(RefundRepository refundRepository,
                             PaymentRepository paymentRepository,
                             BookingRepository bookingRepository,
                             RefundEligibilityService refundEligibilityService,
                             RefundStateMachine refundStateMachine,
                             RazorpayPaymentGateway razorpayPaymentGateway,
                             NotificationService notificationService) {
        this.refundRepository = refundRepository;
        this.paymentRepository = paymentRepository;
        this.bookingRepository = bookingRepository;
        this.refundEligibilityService = refundEligibilityService;
        this.refundStateMachine = refundStateMachine;
        this.razorpayPaymentGateway = razorpayPaymentGateway;
        this.notificationService = notificationService;
    }

    @Override
    @Transactional
    public synchronized RefundResponse processRefund(String paymentId, RefundProcessRequest request, String createdBy) {
        log.info("Initiating refund processing for payment ID: {} by: {}", paymentId, createdBy);

        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", "id", paymentId));

        Booking booking = bookingRepository.findById(payment.getBookingId())
                .orElseThrow(() -> new ResourceNotFoundException("Booking", "id", payment.getBookingId()));

        RefundReason reason = request != null && request.getReason() != null ? request.getReason() : RefundReason.FLIGHT_CANCELLED;
        String description = request != null ? request.getDescription() : null;

        // 1. Validate Eligibility
        RefundEligibilityResponse eligibility = refundEligibilityService.checkPaymentRefundEligibility(paymentId, reason);
        if (!eligibility.isEligible()) {
            if (eligibility.isAlreadyRefunded() && eligibility.getExistingRefundId() != null) {
                Refund existing = refundRepository.findById(eligibility.getExistingRefundId())
                        .orElseThrow(() -> new ResourceNotFoundException("Refund", "id", eligibility.getExistingRefundId()));
                if (existing.getStatus() == RefundStatus.PROCESSING || existing.getStatus() == RefundStatus.REQUESTED) {
                    log.info("Reusing persisted refund idempotency key for payment ID: {}, refund: {}",
                            paymentId, existing.getRefundNumber());
                    if (existing.getStatus() == RefundStatus.REQUESTED) {
                        refundStateMachine.validateTransition(RefundStatus.REQUESTED, RefundStatus.PROCESSING);
                        existing.setStatus(RefundStatus.PROCESSING);
                        existing.setProcessedAt(Instant.now());
                        existing = refundRepository.save(existing);
                    }
                    return submitRefund(existing, booking);
                }
                log.info("Payment ID: {} already has a terminal refund record: {}", paymentId, existing.getId());
                return toDto(existing);
            }
            throw new BadRequestException("Payment is not eligible for refund: " + eligibility.getReason());
        }

        // 2. Create Initial Refund Record (Status: REQUESTED)
        String refundNumber = generateRefundNumber();
        long amountPaise = eligibility.getRefundableAmountPaise();
        BigDecimal amountInr = eligibility.getRefundableAmount();

        Refund refund = Refund.builder()
                .refundNumber(refundNumber)
                .paymentId(paymentId)
                .razorpayPaymentId(payment.getRazorpayPaymentId())
                .bookingId(booking.getId())
                .bookingReference(booking.getBookingReference())
                .userId(booking.getUserId())
                .amount(amountInr)
                .amountPaise(amountPaise)
                .currency(payment.getCurrency() != null ? payment.getCurrency() : "INR")
                .reason(reason)
                .description(description)
                .status(RefundStatus.REQUESTED)
                .createdBy(createdBy)
                .requestedAt(Instant.now())
                .build();

        refund = refundRepository.save(refund);

        // 3. Transition to PROCESSING
        refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.PROCESSING);
        refund.setStatus(RefundStatus.PROCESSING);
        refund.setProcessedAt(Instant.now());
        refund = refundRepository.save(refund);

        return submitRefund(refund, booking);
    }

    /**
     * Submits or retries the exact same refund request using the persisted refund number
     * as Razorpay's idempotency key. A timeout is an unknown outcome, not a definite
     * failure: keep the record PROCESSING so the next attempt reuses the same key.
     */
    private RefundResponse submitRefund(Refund refund, Booking booking) {
        String providerPaymentId = refund.getRazorpayPaymentId();
        if (providerPaymentId == null || providerPaymentId.isBlank()) {
            refund.setFailureReason("A captured Razorpay payment ID is unavailable; manual review is required.");
            refund.setStatus(RefundStatus.FAILED);
            return toDto(refundRepository.save(refund));
        }

        try {
            RazorpayRefundDto gatewayRes = razorpayPaymentGateway.refundPayment(
                    providerPaymentId,
                    refund.getAmountPaise(),
                    refund.getReason() != null ? refund.getReason().name() : "REFUND",
                    refund.getRefundNumber()
            );

            if (gatewayRes == null || gatewayRes.getId() == null || gatewayRes.getId().isBlank()) {
                refund.setFailureReason("Razorpay did not return a refund ID; the same idempotency key will be reused on retry.");
                return toDto(refundRepository.save(refund));
            }
            if (gatewayRes.getAmount() != refund.getAmountPaise()
                    || (gatewayRes.getPaymentId() != null
                    && !providerPaymentId.equals(gatewayRes.getPaymentId()))) {
                refund.setGatewayRefundId(gatewayRes.getId());
                refund.setFailureReason("Razorpay refund response did not match the requested payment and amount; manual review is required.");
                return toDto(refundRepository.save(refund));
            }

            refund.setGatewayRefundId(gatewayRes.getId());
            String providerStatus = gatewayRes.getStatus() != null
                    ? gatewayRes.getStatus().trim().toLowerCase(java.util.Locale.ROOT)
                    : "pending";

            if ("processed".equals(providerStatus)) {
                refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.COMPLETED);
                refund.setStatus(RefundStatus.COMPLETED);
                refund.setFailureReason(null);
                refund.setCompletedAt(Instant.now());
                refund = refundRepository.save(refund);
                log.info("Refund {} completed by Razorpay for payment ID: {} (Gateway Ref: {})",
                        refund.getRefundNumber(), refund.getPaymentId(), gatewayRes.getId());
                sendRefundNotification(refund, booking);
                return toDto(refund);
            }

            if ("failed".equals(providerStatus)) {
                refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.FAILED);
                refund.setStatus(RefundStatus.FAILED);
                refund.setFailureReason("Razorpay reports that the refund failed.");
                refund.setCompletedAt(Instant.now());
                return toDto(refundRepository.save(refund));
            }

            if ("reversed".equals(providerStatus)) {
                refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.REVERSED);
                refund.setStatus(RefundStatus.REVERSED);
                refund.setFailureReason("Razorpay reports that the refund was reversed.");
                refund.setCompletedAt(Instant.now());
                return toDto(refundRepository.save(refund));
            }

            // 'pending', simulated 'created', and future provider statuses remain PROCESSING.
            // Re-submissions use the same X-Refund-Idempotency key and identical body.
            refund.setFailureReason(null);
            refund.setCompletedAt(null);
            refund = refundRepository.save(refund);
            log.info("Refund {} remains PROCESSING at Razorpay (status: {})",
                    refund.getRefundNumber(), providerStatus);
            return toDto(refund);
        } catch (Exception ex) {
            log.error("Refund submission outcome is uncertain for refund {}: {}",
                    refund.getRefundNumber(), ex.getMessage(), ex);
            refund.setFailureReason(
                    "Razorpay has not confirmed the refund outcome. Retry this same refund; its original idempotency key will be reused."
            );
            return toDto(refundRepository.save(refund));
        }
    }

    @Override
    @Transactional
    public synchronized RefundResponse applyGatewayRefundStatus(String gatewayRefundId, String gatewayStatus) {
        if (gatewayRefundId == null || gatewayRefundId.isBlank()) {
            throw new BadRequestException("Gateway refund ID is required");
        }

        Refund refund = refundRepository.findByGatewayRefundId(gatewayRefundId.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Refund", "gatewayRefundId", gatewayRefundId));

        String status = gatewayStatus != null
                ? gatewayStatus.trim().toLowerCase(java.util.Locale.ROOT)
                : "";

        if (refund.getStatus() == RefundStatus.REVERSED || refund.getStatus() == RefundStatus.FAILED
                || (refund.getStatus() == RefundStatus.COMPLETED && !"reversed".equals(status))) {
            // Provider webhook delivery is at-least-once; only a later explicit reversal
            // may move a previously completed refund to REVERSED.
            return toDto(refund);
        }

        if ("pending".equals(status)) {
            return toDto(refund);
        }

        if ("processed".equals(status)) {
            refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.COMPLETED);
            refund.setStatus(RefundStatus.COMPLETED);
            refund.setFailureReason(null);
            refund.setCompletedAt(Instant.now());
            Refund completedRefund = refundRepository.save(refund);

            bookingRepository.findById(completedRefund.getBookingId())
                    .ifPresent(booking -> sendRefundNotification(completedRefund, booking));
            return toDto(completedRefund);
        }

        if ("failed".equals(status)) {
            refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.FAILED);
            refund.setStatus(RefundStatus.FAILED);
            refund.setFailureReason("Razorpay reports that the refund failed.");
            refund.setCompletedAt(Instant.now());
            return toDto(refundRepository.save(refund));
        }

        if ("reversed".equals(status)) {
            refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.REVERSED);
            refund.setStatus(RefundStatus.REVERSED);
            refund.setFailureReason("Razorpay reports that the refund was reversed.");
            refund.setCompletedAt(Instant.now());
            return toDto(refundRepository.save(refund));
        }

        throw new BadRequestException("Unsupported Razorpay refund status");
    }

    @Override
    public List<RefundResponse> processDisruptionRefundsForFlight(String flightId, RefundReason reason, String initiatedBy) {
        log.info("Processing disruption auto-refunds for flight ID: {} (Reason: {})", flightId, reason);

        List<Booking> bookings = bookingRepository.findByFlightId(flightId);
        List<RefundResponse> responses = new ArrayList<>();

        for (Booking booking : bookings) {
            Optional<Payment> paymentOpt = paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc(booking.getId());
            if (paymentOpt.isPresent()) {
                Payment payment = paymentOpt.get();
                RefundEligibilityResponse eligibility = refundEligibilityService.checkPaymentRefundEligibility(payment.getId(), reason);
                if (eligibility.isEligible()) {
                    try {
                        RefundResponse refundRes = processRefund(
                                payment.getId(),
                                new RefundProcessRequest(reason, "Automatic refund due to flight disruption"),
                                initiatedBy
                        );
                        responses.add(refundRes);
                    } catch (Exception ex) {
                        log.warn("Auto-refund failed for payment ID: {}: {}", payment.getId(), ex.getMessage());
                    }
                }
            }
        }

        return responses;
    }

    @Override
    public RefundResponse getRefundById(String refundId, String userId, boolean isAdmin) {
        Refund refund = refundRepository.findById(refundId)
                .orElseThrow(() -> new ResourceNotFoundException("Refund", "id", refundId));

        if (!isAdmin && !refund.getUserId().equals(userId)) {
            // Strict IDOR protection
            throw new ResourceNotFoundException("Refund", "id", refundId);
        }

        return toDto(refund);
    }

    @Override
    public RefundResponse getRefundByBookingId(String bookingId, String userId, boolean isAdmin) {
        Refund refund = refundRepository.findFirstByBookingIdOrderByCreatedAtDesc(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Refund", "bookingId", bookingId));

        if (!isAdmin && !refund.getUserId().equals(userId)) {
            // Strict IDOR protection
            throw new ResourceNotFoundException("Refund", "bookingId", bookingId);
        }

        return toDto(refund);
    }

    @Override
    public PageResponse<RefundResponse> getAllRefunds(RefundStatus status, Pageable pageable) {
        Page<Refund> page;
        if (status != null) {
            page = refundRepository.findByStatus(status, pageable);
        } else {
            page = refundRepository.findAll(pageable);
        }
        return PageResponse.from(page.map(this::toDto));
    }

    private void sendRefundNotification(Refund refund, Booking booking) {
        try {
            String subject = String.format("SmartTravel Refund Processed: %s (PNR: %s)", refund.getRefundNumber(), booking.getBookingReference());
            String body = String.format("Dear Passenger,\n\nA refund of INR %.2f has been successfully processed for booking PNR %s.\nRefund Reference: %s\nGateway Reference: %s\nAmount should reflect in your source payment account within 3-5 business days.",
                    refund.getAmount(), booking.getBookingReference(), refund.getRefundNumber(), refund.getGatewayRefundId());

            notificationService.sendNotification(NotificationSendRequest.builder()
                    .userId(refund.getUserId())
                    .bookingId(booking.getId())
                    .flightId(booking.getFlightId())
                    .notificationType(NotificationType.REFUND_COMPLETED)
                    .channel(NotificationChannel.EMAIL)
                    .subject(subject)
                    .content(body)
                    .eventId("refund_" + refund.getId())
                    .build());
        } catch (Exception ex) {
            log.warn("Failed to dispatch refund notification for refund {}: {}", refund.getRefundNumber(), ex.getMessage());
        }
    }

    private String generateRefundNumber() {
        StringBuilder sb = new StringBuilder("RF-");
        for (int i = 0; i < 12; i++) {
            sb.append(CHARACTERS.charAt(RANDOM.nextInt(CHARACTERS.length())));
        }
        return sb.toString();
    }

    private RefundResponse toDto(Refund refund) {
        return RefundResponse.builder()
                .id(refund.getId())
                .refundNumber(refund.getRefundNumber())
                .paymentId(refund.getPaymentId())
                .razorpayPaymentId(refund.getRazorpayPaymentId())
                .bookingId(refund.getBookingId())
                .bookingReference(refund.getBookingReference())
                .userId(refund.getUserId())
                .amount(refund.getAmount())
                .amountPaise(refund.getAmountPaise())
                .currency(refund.getCurrency())
                .reason(refund.getReason())
                .description(refund.getDescription())
                .status(refund.getStatus())
                .gatewayRefundId(refund.getGatewayRefundId())
                .failureReason(refund.getFailureReason())
                .requestedAt(refund.getRequestedAt())
                .completedAt(refund.getCompletedAt())
                .build();
    }
}
