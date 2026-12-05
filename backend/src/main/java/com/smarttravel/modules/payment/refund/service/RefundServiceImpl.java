package com.smarttravel.modules.payment.refund.service;

import com.smarttravel.common.response.PageResponse;
import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import com.smarttravel.modules.booking.model.Booking;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
import com.smarttravel.modules.notification.dto.NotificationSendRequest;
import com.smarttravel.modules.notification.model.NotificationChannel;
import com.smarttravel.modules.notification.model.NotificationType;
import com.smarttravel.modules.notification.service.NotificationService;
import com.smarttravel.modules.payment.gateway.RazorpayPaymentGateway;
import com.smarttravel.modules.payment.gateway.dto.RazorpayRefundDto;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.model.PaymentMethod;
import com.smarttravel.modules.payment.model.PaymentStatus;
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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.Duration;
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
    private final HotelBookingRepository hotelBookingRepository;
    private final RefundEligibilityService refundEligibilityService;
    private final RefundStateMachine refundStateMachine;
    private final RazorpayPaymentGateway razorpayPaymentGateway;
    private final NotificationService notificationService;

    @org.springframework.beans.factory.annotation.Autowired
    public RefundServiceImpl(RefundRepository refundRepository,
                             PaymentRepository paymentRepository,
                             BookingRepository bookingRepository,
                             @org.springframework.beans.factory.annotation.Autowired(required = false) HotelBookingRepository hotelBookingRepository,
                             RefundEligibilityService refundEligibilityService,
                             RefundStateMachine refundStateMachine,
                             RazorpayPaymentGateway razorpayPaymentGateway,
                             NotificationService notificationService) {
        this.refundRepository = refundRepository;
        this.paymentRepository = paymentRepository;
        this.bookingRepository = bookingRepository;
        this.hotelBookingRepository = hotelBookingRepository;
        this.refundEligibilityService = refundEligibilityService;
        this.refundStateMachine = refundStateMachine;
        this.razorpayPaymentGateway = razorpayPaymentGateway;
        this.notificationService = notificationService;
    }

    public RefundServiceImpl(RefundRepository refundRepository,
                             PaymentRepository paymentRepository,
                             BookingRepository bookingRepository,
                             RefundEligibilityService refundEligibilityService,
                             RefundStateMachine refundStateMachine,
                             RazorpayPaymentGateway razorpayPaymentGateway,
                             NotificationService notificationService) {
        this(refundRepository, paymentRepository, bookingRepository, null,
                refundEligibilityService, refundStateMachine, razorpayPaymentGateway, notificationService);
    }

    @Override
    @Transactional
    public synchronized RefundResponse processRefund(String paymentId, RefundProcessRequest request, String createdBy) {
        return processRefundInternal(paymentId, request, createdBy, null);
    }

    private RefundResponse processRefundInternal(String paymentId, RefundProcessRequest request,
                                                  String createdBy, Instant eligibilityTime) {
        log.info("Initiating refund processing for payment ID: {} by: {}", paymentId, createdBy);

        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", "id", paymentId));

        Booking booking = bookingRepository.findById(payment.getBookingId()).orElse(null);
        HotelBooking hotelBooking = (booking == null && hotelBookingRepository != null)
                ? hotelBookingRepository.findById(payment.getBookingId()).orElse(null)
                : null;
        if (booking == null && hotelBooking == null && payment.getPaymentMethod() == PaymentMethod.DEMO) {
            // Demo hotel refunds are created during hotel cancellation. An admin retry
            // must return that persisted record instead of requiring a flight Booking
            // or submitting a simulated transaction to Razorpay.
            return refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc(paymentId)
                    .map(this::toDto)
                    .orElseThrow(() -> new BadRequestException(
                            "Demo hotel refunds are created automatically when the reservation is cancelled"
                    ));
        }
        if (booking == null && hotelBooking == null) {
            throw new ResourceNotFoundException("Booking", "id", payment.getBookingId());
        }
        if (hotelBooking != null) {
            return processHotelRefundInternal(payment, hotelBooking, request, createdBy);
        }

        RefundReason reason = request != null && request.getReason() != null ? request.getReason() : RefundReason.FLIGHT_CANCELLED;
        String description = request != null ? request.getDescription() : null;

        // 1. Validate Eligibility
        RefundEligibilityResponse eligibility = eligibilityTime == null
                ? refundEligibilityService.checkPaymentRefundEligibility(paymentId, reason)
                : refundEligibilityService.checkPaymentRefundEligibility(paymentId, reason, eligibilityTime);
        if (!eligibility.isEligible()) {
            if (eligibility.isAlreadyRefunded() && eligibility.getExistingRefundId() != null) {
                Refund existing = refundRepository.findById(eligibility.getExistingRefundId())
                        .orElseThrow(() -> new ResourceNotFoundException("Refund", "id", eligibility.getExistingRefundId()));
                if (existing.getStatus() == RefundStatus.PROCESSING || existing.getStatus() == RefundStatus.REQUESTED) {
                    log.info("Reusing persisted refund idempotency key for payment ID: {}, refund: {}",
                            paymentId, existing.getRefundNumber());
                    // Demo refunds are advanced only by the persisted lifecycle scheduler.
                    // Never submit them to Razorpay or accelerate them on an API retry.
                    if (payment.getPaymentMethod() == PaymentMethod.DEMO) {
                        return toDto(existing);
                    }
                    if (existing.getStatus() == RefundStatus.REQUESTED) {
                        refundStateMachine.validateTransition(RefundStatus.REQUESTED, RefundStatus.PROCESSING);
                        existing.setStatus(RefundStatus.PROCESSING);
                        existing.setProcessedAt(Instant.now());
                        existing = refundRepository.save(existing);
                    }
                    return submitRefund(existing, booking.getId(), booking.getBookingReference(), booking.getFlightId());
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

        // Demo refunds are intentionally simulated without contacting a payment gateway.
        // Their REQUESTED -> PROCESSING -> COMPLETED transitions are persisted by the scheduler.
        if (payment.getPaymentMethod() == PaymentMethod.DEMO) {
            return toDto(refund);
        }

        // 3. Transition to PROCESSING
        refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.PROCESSING);
        refund.setStatus(RefundStatus.PROCESSING);
        refund.setProcessedAt(Instant.now());
        refund = refundRepository.save(refund);

        return submitRefund(refund, booking.getId(), booking.getBookingReference(), booking.getFlightId());
    }

    private RefundResponse processHotelRefundInternal(Payment payment, HotelBooking hotelBooking,
                                                      RefundProcessRequest request, String createdBy) {
        if (payment.getPaymentMethod() == PaymentMethod.DEMO) {
            Optional<Refund> existingDemo = refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc(payment.getId());
            if (existingDemo.isPresent()) {
                return toDto(existingDemo.get());
            }
            if (hotelBooking.getStatus() == BookingStatus.CANCELLED
                    && hotelBooking.getRefundAmount() != null
                    && hotelBooking.getRefundAmount().compareTo(BigDecimal.ZERO) > 0) {
                String desc = request != null && request.getDescription() != null
                        ? request.getDescription()
                        : hotelBooking.getCancellationReason();
                return processDemoHotelRefund(
                        payment.getId(),
                        hotelBooking.getId(),
                        hotelBooking.getBookingReference(),
                        hotelBooking.getUserId(),
                        hotelBooking.getRefundAmount(),
                        desc
                );
            }
            throw new BadRequestException("Demo hotel refunds are created automatically when the reservation is cancelled");
        }

        Optional<Refund> existingOpt = refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc(payment.getId());
        if (existingOpt.isPresent()) {
            Refund existing = existingOpt.get();
            if (existing.getStatus() == RefundStatus.REQUESTED) {
                refundStateMachine.validateTransition(RefundStatus.REQUESTED, RefundStatus.PROCESSING);
                existing.setStatus(RefundStatus.PROCESSING);
                existing.setProcessedAt(Instant.now());
                existing = refundRepository.save(existing);
            }
            if (existing.getStatus() == RefundStatus.PROCESSING) {
                return submitRefund(existing, hotelBooking.getId(), hotelBooking.getBookingReference(), null);
            }
            return toDto(existing);
        }

        if (payment.getPaymentStatus() != PaymentStatus.VERIFIED) {
            throw new BadRequestException("Payment is not verified; only captured/verified payments are eligible for refund.");
        }

        BigDecimal refundableAmount = hotelBooking.getStatus() == BookingStatus.CANCELLED && hotelBooking.getRefundAmount() != null
                ? hotelBooking.getRefundAmount()
                : payment.getAmount();
        if (refundableAmount == null || refundableAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("No monetary refund is applicable for this hotel booking");
        }
        if (payment.getAmount() != null && refundableAmount.compareTo(payment.getAmount()) > 0) {
            refundableAmount = payment.getAmount();
        }

        BigDecimal normalizedAmount = refundableAmount.setScale(2, java.math.RoundingMode.HALF_UP);
        long amountPaise = normalizedAmount.movePointRight(2).longValueExact();
        if (payment.getAmountPaise() != null && amountPaise > payment.getAmountPaise()) {
            amountPaise = payment.getAmountPaise();
        }

        RefundReason reason = request != null && request.getReason() != null
                ? request.getReason()
                : RefundReason.CUSTOMER_CANCELLATION;
        String description = request != null && request.getDescription() != null
                ? request.getDescription()
                : hotelBooking.getCancellationReason();

        Refund refund = Refund.builder()
                .refundNumber(generateRefundNumber())
                .paymentId(payment.getId())
                .razorpayPaymentId(payment.getRazorpayPaymentId())
                .bookingId(hotelBooking.getId())
                .bookingReference(hotelBooking.getBookingReference())
                .userId(hotelBooking.getUserId())
                .amount(normalizedAmount)
                .amountPaise(amountPaise)
                .currency(payment.getCurrency() != null ? payment.getCurrency() : "INR")
                .reason(reason)
                .description(description)
                .status(RefundStatus.REQUESTED)
                .createdBy(createdBy)
                .requestedAt(Instant.now())
                .build();

        refund = refundRepository.save(refund);

        refundStateMachine.validateTransition(refund.getStatus(), RefundStatus.PROCESSING);
        refund.setStatus(RefundStatus.PROCESSING);
        refund.setProcessedAt(Instant.now());
        refund = refundRepository.save(refund);

        return submitRefund(refund, hotelBooking.getId(), hotelBooking.getBookingReference(), null);
    }

    /**
     * Submits or retries the exact same refund request using the persisted refund number
     * as Razorpay's idempotency key. A timeout is an unknown outcome, not a definite
     * failure: keep the record PROCESSING so the next attempt reuses the same key.
     */
    private RefundResponse submitRefund(Refund refund, String bookingId, String bookingReference, String flightId) {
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
                sendRefundNotification(refund, bookingId, bookingReference, flightId);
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
    public synchronized RefundResponse ensureRefundForCancelledBooking(String bookingId, String userId, boolean isAdmin) {
        Booking booking = (isAdmin
                ? bookingRepository.findById(bookingId)
                : bookingRepository.findByIdAndUserId(bookingId, userId))
                .orElseThrow(() -> new ResourceNotFoundException("Booking", "id", bookingId));

        if (booking.getStatus() != BookingStatus.CANCELLED) {
            throw new BadRequestException("A refund can only be requested for a cancelled booking");
        }

        // Return any existing refund, including terminal states, instead of creating a duplicate.
        Optional<Refund> existingRefund = refundRepository.findFirstByBookingIdOrderByCreatedAtDesc(bookingId);
        if (existingRefund.isPresent()) {
            Refund existing = existingRefund.get();
            if (!isAdmin && !java.util.Objects.equals(existing.getUserId(), booking.getUserId())) {
                throw new ResourceNotFoundException("Refund", "bookingId", bookingId);
            }
            return toDto(existing);
        }

        Payment payment = paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc(bookingId)
                .orElseThrow(() -> new BadRequestException("No payment record exists for this cancelled booking; no refund can be initiated"));

        if (!bookingId.equals(payment.getBookingId())
                || (payment.getUserId() != null && !java.util.Objects.equals(payment.getUserId(), booking.getUserId()))) {
            throw new ResourceNotFoundException("Payment", "bookingId", bookingId);
        }
        if (payment.getPaymentStatus() != PaymentStatus.VERIFIED) {
            throw new BadRequestException("The booking payment is not verified; a refund cannot be initiated");
        }

        RefundProcessRequest request = new RefundProcessRequest(
                RefundReason.CUSTOMER_CANCELLATION,
                booking.getCancellationReason()
        );

        // Evaluate the cancellation policy at the original cancellation instant, not today.
        // This prevents a delayed recovery request from reducing the customer's refund tier.
        return processRefundInternal(payment.getId(), request, userId, booking.getCancelledAt());
    }

    @Override
    @Transactional
    public synchronized RefundResponse processDemoHotelRefund(String paymentId, String bookingId,
                                                               String bookingReference, String userId,
                                                               BigDecimal amount, String description) {
        Payment payment = paymentRepository.findByIdAndUserId(paymentId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", "id", paymentId));

        if (!bookingId.equals(payment.getBookingId())
                || !java.util.Objects.equals(bookingReference, payment.getBookingReference())) {
            throw new ResourceNotFoundException("Payment", "bookingId", bookingId);
        }
        if (payment.getPaymentMethod() != PaymentMethod.DEMO
                || payment.getPaymentStatus() != PaymentStatus.VERIFIED) {
            throw new BadRequestException("Only verified demo hotel payments can use simulated refunds");
        }
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0
                || payment.getAmount() == null || amount.compareTo(payment.getAmount()) > 0) {
            throw new BadRequestException("Demo refund amount must be positive and cannot exceed the captured payment");
        }

        // A payment may only have one refund record. Repeated cancellation requests
        // return the existing record instead of creating duplicate refunds.
        Optional<Refund> existing = refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc(paymentId);
        if (existing.isPresent()) {
            Refund existingRefund = existing.get();
            // A payment-scoped idempotency hit must still belong to the same owner
            // and hotel booking. Do not return another booking's refund on corrupted
            // or legacy data merely because a payment ID was reused.
            if (!java.util.Objects.equals(existingRefund.getUserId(), userId)
                    || (existingRefund.getBookingId() != null
                    && !java.util.Objects.equals(existingRefund.getBookingId(), bookingId))
                    || (existingRefund.getBookingReference() != null
                    && !java.util.Objects.equals(existingRefund.getBookingReference(), bookingReference))) {
                throw new ResourceNotFoundException("Refund", "paymentId", paymentId);
            }
            return toDto(existingRefund);
        }

        BigDecimal normalizedAmount = amount.setScale(2, java.math.RoundingMode.HALF_UP);
        long amountPaise = normalizedAmount.movePointRight(2).longValueExact();
        Instant requestedAt = Instant.now();
        Refund refund = Refund.builder()
                .refundNumber(generateRefundNumber())
                .paymentId(paymentId)
                .razorpayPaymentId(payment.getRazorpayPaymentId())
                .bookingId(bookingId)
                .bookingReference(bookingReference)
                .userId(userId)
                .amount(normalizedAmount)
                .amountPaise(amountPaise)
                .currency(payment.getCurrency() != null ? payment.getCurrency() : "INR")
                .reason(RefundReason.CUSTOMER_CANCELLATION)
                .description(description)
                .status(RefundStatus.REQUESTED)
                .createdBy(userId)
                .requestedAt(requestedAt)
                .build();

        return toDto(refundRepository.save(refund));
    }

    /**
     * Advances only DEMO refunds. The source timestamps and every state transition are
     * stored in MongoDB, so progress survives refreshes, logouts, and server restarts.
     */
    @Scheduled(fixedDelayString = "${smarttravel.refunds.demo.scheduler-delay-ms:5000}")
    @Transactional
    public synchronized void advanceDemoRefundLifecycle() {
        Instant now = Instant.now();
        List<Refund> activeRefunds = refundRepository.findByStatusIn(
                List.of(RefundStatus.REQUESTED, RefundStatus.PROCESSING));

        for (Refund refund : activeRefunds) {
            try {
                Payment payment = paymentRepository.findById(refund.getPaymentId()).orElse(null);
                if (payment == null || payment.getPaymentMethod() != PaymentMethod.DEMO) {
                    continue;
                }

                Instant requestedAt = refund.getRequestedAt() != null
                        ? refund.getRequestedAt() : refund.getCreatedAt();
                if (requestedAt == null) {
                    log.warn("Skipping demo refund {} because its request timestamp is missing", refund.getRefundNumber());
                    continue;
                }

                long elapsedSeconds = Duration.between(requestedAt, now).getSeconds();
                if (refund.getStatus() == RefundStatus.REQUESTED && elapsedSeconds >= 60) {
                    refundStateMachine.validateTransition(RefundStatus.REQUESTED, RefundStatus.PROCESSING);
                    refund.setStatus(RefundStatus.PROCESSING);
                    refund.setProcessedAt(now);
                    refund = refundRepository.save(refund);
                }

                if (refund.getStatus() == RefundStatus.PROCESSING && elapsedSeconds >= 180) {
                    refundStateMachine.validateTransition(RefundStatus.PROCESSING, RefundStatus.COMPLETED);
                    refund.setStatus(RefundStatus.COMPLETED);
                    refund.setCompletedAt(now);
                    refund.setFailureReason(null);
                    Refund completed = refundRepository.save(refund);
                    log.info("Demo refund {} completed without a gateway transaction", completed.getRefundNumber());
                    String flightId = bookingRepository.findById(completed.getBookingId())
                            .map(Booking::getFlightId)
                            .orElse(null);
                    sendRefundNotification(completed, completed.getBookingId(), completed.getBookingReference(), flightId);
                }
            } catch (Exception ex) {
                log.warn("Could not advance demo refund {}: {}", refund.getRefundNumber(), ex.getMessage());
            }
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
                    .ifPresentOrElse(
                            booking -> sendRefundNotification(completedRefund, booking.getId(), booking.getBookingReference(), booking.getFlightId()),
                            () -> sendRefundNotification(completedRefund, completedRefund.getBookingId(), completedRefund.getBookingReference(), null)
                    );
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

        if (!isAdmin && !java.util.Objects.equals(refund.getUserId(), userId)) {
            // Strict IDOR protection
            throw new ResourceNotFoundException("Refund", "id", refundId);
        }

        return toDto(refund);
    }

    @Override
    public RefundResponse getRefundByBookingId(String bookingId, String userId, boolean isAdmin) {
        Refund refund = refundRepository.findFirstByBookingIdOrderByCreatedAtDesc(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Refund", "bookingId", bookingId));

        if (!isAdmin && !java.util.Objects.equals(refund.getUserId(), userId)) {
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

    private void sendRefundNotification(Refund refund, String bookingId, String bookingReference, String flightId) {
        try {
            String pnr = bookingReference != null ? bookingReference : bookingId;
            String gatewayRef = refund.getGatewayRefundId() != null ? refund.getGatewayRefundId() : "DEMO-SIMULATED";
            String subject = String.format("SmartTravel Refund Processed: %s (Ref: %s)", refund.getRefundNumber(), pnr);
            String body = String.format("Dear Traveler,\n\nA refund of INR %.2f has been successfully processed for booking %s.\nRefund Reference: %s\nGateway Reference: %s\nAmount should reflect in your source payment account within 3-5 business days.",
                    refund.getAmount(), pnr, refund.getRefundNumber(), gatewayRef);

            notificationService.sendNotification(NotificationSendRequest.builder()
                    .userId(refund.getUserId())
                    .bookingId(bookingId)
                    .flightId(flightId)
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
                .processedAt(refund.getProcessedAt())
                .completedAt(refund.getCompletedAt())
                .build();
    }
}
