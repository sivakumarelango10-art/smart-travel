package com.smarttravel.modules.payment.service;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ConflictException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import com.smarttravel.modules.booking.model.Booking;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.booking.service.BookingStateMachine;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
import com.smarttravel.modules.notification.service.NotificationService;
import com.smarttravel.modules.notification.dto.NotificationSendRequest;
import com.smarttravel.modules.notification.model.NotificationChannel;
import com.smarttravel.modules.notification.model.NotificationType;
import com.smarttravel.modules.payment.config.RazorpayProperties;
import com.smarttravel.modules.payment.dto.PaymentOrderCreateRequest;
import com.smarttravel.modules.payment.dto.PaymentOrderResponse;
import com.smarttravel.modules.payment.dto.PaymentResponse;
import com.smarttravel.modules.payment.dto.PaymentVerificationRequest;
import com.smarttravel.modules.payment.gateway.RazorpayPaymentGateway;
import com.smarttravel.modules.payment.gateway.dto.RazorpayOrderDto;
import com.smarttravel.modules.payment.mapper.PaymentMapper;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.model.PaymentMethod;
import com.smarttravel.modules.payment.model.PaymentStatus;
import com.smarttravel.modules.payment.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Production implementation of PaymentService providing idempotent order generation,
 * cryptographic HMAC signature verification, and booking lifecycle synchronization.
 */
@Service
public class PaymentServiceImpl implements PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);

    private final PaymentRepository paymentRepository;
    private final BookingRepository bookingRepository;
    private final RazorpayPaymentGateway razorpayGateway;
    private final PaymentStateMachine paymentStateMachine;
    private final BookingStateMachine bookingStateMachine;
    private final PaymentMapper paymentMapper;
    private final RazorpayProperties razorpayProperties;
    private final com.smarttravel.modules.ticket.service.TicketService ticketService;
    private final com.smarttravel.modules.flight.service.SeatMapService seatMapService;
    private final HotelBookingRepository hotelBookingRepository;
    private final MongoTemplate mongoTemplate;
    private final NotificationService notificationService;

    @org.springframework.beans.factory.annotation.Value("${smarttravel.payment.demo.enabled:false}")
    private boolean demoPaymentsEnabled;

    @org.springframework.beans.factory.annotation.Autowired
    public PaymentServiceImpl(PaymentRepository paymentRepository,
                              BookingRepository bookingRepository,
                              RazorpayPaymentGateway razorpayGateway,
                              PaymentStateMachine paymentStateMachine,
                              BookingStateMachine bookingStateMachine,
                              PaymentMapper paymentMapper,
                              RazorpayProperties razorpayProperties,
                              @org.springframework.context.annotation.Lazy @org.springframework.beans.factory.annotation.Autowired(required = false) com.smarttravel.modules.ticket.service.TicketService ticketService,
                              @org.springframework.context.annotation.Lazy @org.springframework.beans.factory.annotation.Autowired(required = false) com.smarttravel.modules.flight.service.SeatMapService seatMapService,
                              @org.springframework.beans.factory.annotation.Autowired(required = false) HotelBookingRepository hotelBookingRepository,
                              @org.springframework.beans.factory.annotation.Autowired(required = false) MongoTemplate mongoTemplate,
                              @org.springframework.context.annotation.Lazy @org.springframework.beans.factory.annotation.Autowired(required = false) NotificationService notificationService) {
        this.paymentRepository = paymentRepository;
        this.bookingRepository = bookingRepository;
        this.razorpayGateway = razorpayGateway;
        this.paymentStateMachine = paymentStateMachine;
        this.bookingStateMachine = bookingStateMachine;
        this.paymentMapper = paymentMapper;
        this.razorpayProperties = razorpayProperties;
        this.ticketService = ticketService;
        this.seatMapService = seatMapService;
        this.hotelBookingRepository = hotelBookingRepository;
        this.mongoTemplate = mongoTemplate;
        this.notificationService = notificationService;
    }

    public PaymentServiceImpl(PaymentRepository paymentRepository,
                              BookingRepository bookingRepository,
                              RazorpayPaymentGateway razorpayGateway,
                              PaymentStateMachine paymentStateMachine,
                              BookingStateMachine bookingStateMachine,
                              PaymentMapper paymentMapper,
                              RazorpayProperties razorpayProperties,
                              com.smarttravel.modules.ticket.service.TicketService ticketService,
                              com.smarttravel.modules.flight.service.SeatMapService seatMapService) {
        this(paymentRepository, bookingRepository, razorpayGateway, paymentStateMachine, bookingStateMachine,
                paymentMapper, razorpayProperties, ticketService, seatMapService, null, null, null);
    }

    public PaymentServiceImpl(PaymentRepository paymentRepository,
                              BookingRepository bookingRepository,
                              RazorpayPaymentGateway razorpayGateway,
                              PaymentStateMachine paymentStateMachine,
                              BookingStateMachine bookingStateMachine,
                              PaymentMapper paymentMapper,
                              RazorpayProperties razorpayProperties) {
        this(paymentRepository, bookingRepository, razorpayGateway, paymentStateMachine, bookingStateMachine,
                paymentMapper, razorpayProperties, null, null, null, null, null);
    }

    @Override
    public synchronized PaymentOrderResponse createPaymentOrder(PaymentOrderCreateRequest request, String userId, String userEmail) {
        String bookingId = request.getBookingId();
        log.info("Initiating payment order creation for booking ID: {} (user: {})", bookingId, userId);

        // 1. Fetch booking (flight Booking first, then HotelBooking) and enforce ownership
        Booking booking = bookingRepository.findById(bookingId)
                .or(() -> bookingRepository.findByBookingReference(bookingId.toUpperCase()))
                .orElse(null);
        HotelBooking hotelBooking = booking == null
                ? HotelBookingPaymentSupport.findHotelBookingByIdOrRef(hotelBookingRepository, bookingId).orElse(null)
                : null;

        if (booking == null && hotelBooking == null) {
            throw new ResourceNotFoundException("Booking", "id", bookingId);
        }

        String resolvedId = booking != null ? booking.getId() : hotelBooking.getId();
        String resolvedRef = booking != null ? booking.getBookingReference() : hotelBooking.getBookingReference();
        String ownerId = booking != null ? booking.getUserId() : hotelBooking.getUserId();
        BookingStatus status = booking != null ? booking.getStatus() : hotelBooking.getStatus();
        BigDecimal totalAmount = booking != null ? booking.getTotalAmount() : hotelBooking.getTotalAmount();
        String currency = booking != null ? booking.getCurrency() : hotelBooking.getCurrency();
        if (currency == null || currency.isBlank()) {
            currency = "INR";
        }

        if (!ownerId.equals(userId)) {
            log.warn("Unauthorized attempt to create payment for booking ID: {} by user: {}", bookingId, userId);
            throw new ResourceNotFoundException("Booking", "id", bookingId);
        }

        // 2. Validate booking state
        if (status == BookingStatus.CANCELLED) {
            throw new ConflictException("Cannot create payment for a cancelled booking");
        }
        if (status == BookingStatus.EXPIRED || (hotelBooking != null && status == BookingStatus.PENDING
                && hotelBooking.getExpiresAt() != null && hotelBooking.getExpiresAt().isBefore(Instant.now()))) {
            throw new ConflictException("Cannot create payment for an expired booking");
        }
        if (hotelBooking != null && (status == BookingStatus.CONFIRMED
                || "PAID".equalsIgnoreCase(hotelBooking.getPaymentStatus())
                || "COMPLETED".equalsIgnoreCase(hotelBooking.getPaymentStatus()))) {
            throw new ConflictException("Booking is already confirmed and paid");
        }

        // 3. Idempotency Check: Return existing active order if already created and pending
        Optional<Payment> existingOrder = paymentRepository.findFirstByBookingIdAndPaymentStatusIn(
                resolvedId, List.of(PaymentStatus.ORDER_CREATED, PaymentStatus.PENDING));
        if (existingOrder.isPresent()) {
            Payment activePayment = existingOrder.get();
            log.info("Returning existing active payment order: {} for booking ID: {}", activePayment.getRazorpayOrderId(), bookingId);
            return paymentMapper.toOrderResponse(activePayment, razorpayProperties.getKeyId());
        }

        // Check if already paid and verified
        Optional<Payment> verifiedPayment = paymentRepository.findFirstByBookingIdAndPaymentStatusIn(
                resolvedId, List.of(PaymentStatus.VERIFIED));
        if (verifiedPayment.isPresent()) {
            throw new ConflictException("Booking is already confirmed and paid");
        }

        // 4. Calculate authoritative amount in paise
        if (totalAmount == null || totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Booking total amount must be greater than zero");
        }

        long amountInPaise = totalAmount.multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();

        // 5. Call Razorpay Gateway to create order
        Map<String, String> notes = new HashMap<>();
        notes.put("bookingId", resolvedId);
        notes.put("bookingReference", resolvedRef);
        notes.put("bookingType", hotelBooking != null ? "HOTEL" : "FLIGHT");
        if (hotelBooking != null && hotelBooking.getHotelId() != null) {
            notes.put("hotelId", hotelBooking.getHotelId());
        }
        if (request.getNotes() != null && !request.getNotes().isBlank()) {
            notes.put("userNotes", request.getNotes());
        }

        RazorpayOrderDto orderDto = razorpayGateway.createOrder(
                resolvedRef,
                amountInPaise,
                currency,
                notes
        );

        // 6. Persist Payment document and link order reference on hotel bookings
        Payment payment = Payment.builder()
                .bookingId(resolvedId)
                .bookingReference(resolvedRef)
                .userId(userId)
                .userEmail(userEmail)
                .razorpayOrderId(orderDto.getId())
                .amount(totalAmount)
                .amountPaise(amountInPaise)
                .currency(currency)
                .paymentStatus(PaymentStatus.ORDER_CREATED)
                .paymentMethod(PaymentMethod.RAZORPAY)
                .description(request.getNotes())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        Payment savedPayment = paymentRepository.save(payment);
        if (hotelBooking != null && hotelBookingRepository != null) {
            hotelBooking.setRazorpayOrderId(orderDto.getId());
            if (hotelBooking.getPaymentStatus() == null || "PENDING".equalsIgnoreCase(hotelBooking.getPaymentStatus())
                    || "FAILED".equalsIgnoreCase(hotelBooking.getPaymentStatus())) {
                hotelBooking.setPaymentStatus("ORDER_CREATED");
            }
            hotelBooking.setUpdatedAt(Instant.now());
            hotelBookingRepository.save(hotelBooking);
        }
        log.info("Payment record created with ID: {} and Razorpay Order ID: {}", savedPayment.getId(), savedPayment.getRazorpayOrderId());

        return paymentMapper.toOrderResponse(savedPayment, razorpayProperties.getKeyId());
    }

    @Override
    public PaymentResponse verifyPayment(PaymentVerificationRequest request, String userId, String userEmail) {
        String orderId = request.getRazorpayOrderId();
        log.info("Initiating payment signature verification for Razorpay Order ID: {} (user: {})", orderId, userId);

        // 1. Fetch payment by Razorpay Order ID and verify ownership
        Payment payment = paymentRepository.findByRazorpayOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", "razorpayOrderId", orderId));

        if (!payment.getUserId().equals(userId)) {
            log.warn("Unauthorized attempt to verify payment order: {} by user: {}", orderId, userId);
            throw new ResourceNotFoundException("Payment", "razorpayOrderId", orderId);
        }

        // 2. Fetch associated booking (Flight Booking or HotelBooking)
        Booking booking = bookingRepository.findById(payment.getBookingId()).orElse(null);
        HotelBooking hotelBooking = (booking == null && hotelBookingRepository != null)
                ? hotelBookingRepository.findById(payment.getBookingId()).orElse(null)
                : null;

        // 3. Idempotency check: If already verified, ensure hotel/flight state is synced and return existing state
        if (payment.getPaymentStatus() == PaymentStatus.VERIFIED) {
            log.info("Payment order: {} is already VERIFIED. Returning idempotent response.", orderId);
            if (hotelBooking != null && hotelBooking.getStatus() == BookingStatus.PENDING) {
                HotelBookingPaymentSupport.confirmHotelBooking(
                        hotelBooking, orderId, payment.getRazorpayPaymentId(),
                        hotelBookingRepository, mongoTemplate, bookingStateMachine);
                HotelBookingPaymentSupport.notifyHotelConfirmed(hotelBooking, payment.getRazorpayPaymentId(), notificationService);
            }
            return paymentMapper.toResponse(payment);
        }

        if (booking == null && hotelBooking == null) {
            throw new ResourceNotFoundException("Booking", "id", payment.getBookingId());
        }

        BookingStatus status = booking != null ? booking.getStatus() : hotelBooking.getStatus();
        if (status == BookingStatus.CANCELLED) {
            throw new ConflictException("Cannot verify payment for a cancelled booking");
        }
        if (status == BookingStatus.EXPIRED) {
            throw new ConflictException("Cannot verify payment for an expired booking");
        }

        // 4. Perform cryptographic HMAC-SHA256 signature verification
        boolean isValidSignature = razorpayGateway.verifyPaymentSignature(
                request.getRazorpayOrderId(),
                request.getRazorpayPaymentId(),
                request.getRazorpaySignature()
        );

        if (!isValidSignature) {
            log.warn("Invalid payment signature received for order ID: {}", orderId);
            payment.setPaymentStatus(PaymentStatus.FAILED);
            payment.setFailureReason("Invalid signature verification");
            payment.setUpdatedAt(Instant.now());
            paymentRepository.save(payment);
            if (hotelBooking != null && hotelBookingRepository != null && hotelBooking.getStatus() == BookingStatus.PENDING) {
                hotelBooking.setPaymentStatus("FAILED");
                hotelBooking.setUpdatedAt(Instant.now());
                hotelBookingRepository.save(hotelBooking);
            }
            throw new BadRequestException("Payment signature verification failed");
        }

        // 5. Confirm booking state before finalizing VERIFIED payment status
        if (hotelBooking != null) {
            HotelBookingPaymentSupport.SettlementOutcome outcome = HotelBookingPaymentSupport.confirmHotelBooking(
                    hotelBooking, orderId, request.getRazorpayPaymentId(),
                    hotelBookingRepository, mongoTemplate, bookingStateMachine);
            if (outcome == HotelBookingPaymentSupport.SettlementOutcome.LATE_CONFLICT) {
                payment.setRazorpayPaymentId(request.getRazorpayPaymentId());
                payment.setFailureReason("LATE_PAYMENT_CONFLICT: Hotel booking is " + hotelBooking.getStatus());
                payment.setUpdatedAt(Instant.now());
                paymentRepository.save(payment);
                throw new ConflictException("Cannot verify payment for a cancelled or expired booking");
            }
        } else if (booking.getStatus() != BookingStatus.CONFIRMED) {
            bookingStateMachine.validateTransition(booking.getStatus(), BookingStatus.CONFIRMED);
            booking.setStatus(BookingStatus.CONFIRMED);
            booking.setUpdatedAt(Instant.now());
            bookingRepository.save(booking);
            log.info("Booking ID: {} confirmed following successful payment verification", booking.getId());
        }

        // 6. Transition payment status to VERIFIED
        if (payment.getPaymentStatus() != PaymentStatus.FAILED) {
            paymentStateMachine.validateTransition(payment.getPaymentStatus(), PaymentStatus.VERIFIED);
        } else {
            log.info("Payment for order ID: {} previously marked FAILED is now successfully verified upon retry", orderId);
        }
        payment.setPaymentStatus(PaymentStatus.VERIFIED);
        payment.setFailureReason(null);
        payment.setRazorpayPaymentId(request.getRazorpayPaymentId());
        payment.setRazorpaySignature(request.getRazorpaySignature());
        payment.setVerifiedAt(Instant.now());
        payment.setUpdatedAt(Instant.now());
        Payment savedPayment = paymentRepository.save(payment);

        // 7. Post-confirmation actions
        if (hotelBooking != null) {
            log.info("Hotel Booking ID: {} (ref: {}) confirmed following payment verification",
                    hotelBooking.getId(), hotelBooking.getBookingReference());
            HotelBookingPaymentSupport.notifyHotelConfirmed(hotelBooking, request.getRazorpayPaymentId(), notificationService);
        } else {
            if (ticketService != null) {
                try {
                    ticketService.issueTicket(booking.getId());
                } catch (Exception ex) {
                    log.warn("Non-fatal: Ticket issuance error during payment verification for booking ID: {}", booking.getId(), ex);
                }
            }
            if (seatMapService != null) {
                try {
                    seatMapService.confirmSeats(booking.getId());
                } catch (Exception ex) {
                    log.warn("Non-fatal: Error confirming seats during payment verification for booking ID: {}", booking.getId(), ex);
                }
            }
            notifyFlightBookingConfirmed(booking, userEmail);
        }

        return paymentMapper.toResponse(savedPayment);
    }

    @Override
    public synchronized PaymentResponse completeDemoPayment(String bookingId, String userId, String userEmail) {
        if (!demoPaymentsEnabled) {
            throw new ConflictException("Demo payments are disabled");
        }
        if (bookingId == null || bookingId.isBlank()) {
            throw new BadRequestException("Booking ID is required");
        }

        Booking booking = bookingRepository.findById(bookingId).orElse(null);
        HotelBooking hotelBooking = booking == null && hotelBookingRepository != null
                ? HotelBookingPaymentSupport.findHotelBookingByIdOrRef(hotelBookingRepository, bookingId).orElse(null)
                : null;
        if (booking == null && hotelBooking == null) {
            throw new ResourceNotFoundException("Booking", "id", bookingId);
        }

        String resolvedId = booking != null ? booking.getId() : hotelBooking.getId();
        String ownerId = booking != null ? booking.getUserId() : hotelBooking.getUserId();
        String reference = booking != null ? booking.getBookingReference() : hotelBooking.getBookingReference();
        BigDecimal amount = booking != null ? booking.getTotalAmount() : hotelBooking.getTotalAmount();
        String currency = booking != null ? booking.getCurrency() : hotelBooking.getCurrency();
        BookingStatus status = booking != null ? booking.getStatus() : hotelBooking.getStatus();
        Instant expiresAt = booking != null ? booking.getExpiresAt() : hotelBooking.getExpiresAt();

        if (ownerId == null || !ownerId.equals(userId)) {
            throw new ResourceNotFoundException("Booking", "id", bookingId);
        }

        Optional<Payment> verified = paymentRepository.findFirstByBookingIdAndPaymentStatusIn(
                resolvedId, List.of(PaymentStatus.VERIFIED));
        if (verified.isPresent()) {
            return paymentMapper.toResponse(verified.get());
        }

        Optional<Payment> activeDemo = paymentRepository.findFirstByBookingIdAndPaymentStatusIn(
                        resolvedId, List.of(PaymentStatus.ORDER_CREATED, PaymentStatus.PENDING))
                .filter(p -> p.getPaymentMethod() == PaymentMethod.DEMO);

        if (status == BookingStatus.CANCELLED || status == BookingStatus.EXPIRED
                || (expiresAt != null && expiresAt.isBefore(Instant.now()))) {
            throw new ConflictException("Cannot complete demo payment for a cancelled or expired booking");
        }
        if (status != BookingStatus.PENDING && !(status == BookingStatus.CONFIRMED && activeDemo.isPresent())) {
            throw new ConflictException("Booking is not awaiting payment");
        }
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Booking total amount must be greater than zero");
        }

        Instant now = Instant.now();
        long amountPaise = amount.multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        Payment payment = activeDemo.orElseGet(() -> Payment.builder()
                .bookingId(resolvedId)
                .bookingReference(reference)
                .userId(userId)
                .userEmail(userEmail)
                .razorpayOrderId("demo_order_" + java.util.UUID.randomUUID().toString().replace("-", ""))
                .razorpayPaymentId("demo_pay_" + java.util.UUID.randomUUID().toString().replace("-", ""))
                .amount(amount)
                .amountPaise(amountPaise)
                .currency(currency == null || currency.isBlank() ? "INR" : currency)
                .paymentStatus(PaymentStatus.ORDER_CREATED)
                .paymentMethod(PaymentMethod.DEMO)
                .description("Demo payment — no real money charged")
                .createdAt(now)
                .updatedAt(now)
                .build());

        // Persist an idempotent demo attempt before changing booking state. If settlement
        // is interrupted, the same ORDER_CREATED attempt can safely be retried.
        payment.setUpdatedAt(now);
        payment = paymentRepository.save(payment);

        if (booking != null && booking.getStatus() == BookingStatus.PENDING) {
            bookingStateMachine.validateTransition(BookingStatus.PENDING, BookingStatus.CONFIRMED);
            booking.setStatus(BookingStatus.CONFIRMED);
            booking.setUpdatedAt(now);
            bookingRepository.save(booking);
        } else if (hotelBooking != null) {
            HotelBookingPaymentSupport.SettlementOutcome outcome = HotelBookingPaymentSupport.confirmHotelBooking(
                    hotelBooking, payment.getRazorpayOrderId(), payment.getRazorpayPaymentId(),
                    hotelBookingRepository, mongoTemplate, bookingStateMachine);
            if (outcome == HotelBookingPaymentSupport.SettlementOutcome.LATE_CONFLICT) {
                throw new ConflictException("Cannot complete demo payment for a cancelled or expired hotel booking");
            }
        }

        paymentStateMachine.validateTransition(payment.getPaymentStatus(), PaymentStatus.VERIFIED);
        payment.setPaymentStatus(PaymentStatus.VERIFIED);
        payment.setVerifiedAt(Instant.now());
        payment.setUpdatedAt(Instant.now());
        Payment savedPayment = paymentRepository.save(payment);

        if (booking != null) {
            if (ticketService != null) {
                try {
                    ticketService.issueTicket(booking.getId());
                } catch (Exception ex) {
                    log.warn("Non-fatal: Demo payment ticket issuance failed for booking {}", booking.getId(), ex);
                }
            }
            if (seatMapService != null) {
                try {
                    seatMapService.confirmSeats(booking.getId());
                } catch (Exception ex) {
                    log.warn("Non-fatal: Demo payment seat confirmation failed for booking {}", booking.getId(), ex);
                }
            }
            notifyFlightBookingConfirmed(booking, userEmail);
        } else {
            HotelBookingPaymentSupport.notifyHotelConfirmed(hotelBooking, payment.getRazorpayPaymentId(), notificationService);
        }

        log.info("Demo payment completed for booking {} ({}); no real funds were transferred", resolvedId, reference);
        return paymentMapper.toResponse(savedPayment);
    }


    /** Creates an in-app and email notification after a flight booking is successfully paid. */
    private void notifyFlightBookingConfirmed(Booking booking, String userEmail) {
        if (notificationService == null || booking == null || booking.getUserId() == null) {
            return;
        }
        try {
            String reference = booking.getBookingReference();
            String recipient = userEmail != null && !userEmail.isBlank() ? userEmail : "";
            String currency = booking.getCurrency() != null && !booking.getCurrency().isBlank()
                    ? booking.getCurrency() : "INR";
            notificationService.sendNotification(NotificationSendRequest.builder()
                    .userId(booking.getUserId())
                    .bookingId(booking.getId())
                    .flightId(booking.getFlightId())
                    .notificationType(NotificationType.FLIGHT_BOOKING_CONFIRMED)
                    .channel(NotificationChannel.EMAIL)
                    .recipient(recipient)
                    .subject("Flight Booking Confirmed: " + reference)
                    .content(String.format("Your flight booking (%s) is confirmed. Amount paid: %s %s. Your e-ticket is available in My Bookings.",
                            reference, currency, booking.getTotalAmount()))
                    .eventId("flight_conf_" + booking.getId())
                    .build());
        } catch (Exception ex) {
            log.warn("Non-fatal: Failed to dispatch flight confirmation notification for booking {}: {}",
                    booking.getId(), ex.getMessage());
        }
    }

    @Override
    public PaymentResponse getPaymentById(String paymentId, String userId, boolean isAdmin) {
        log.debug("Fetching payment by ID: {} (user: {}, isAdmin: {})", paymentId, userId, isAdmin);
        Payment payment;
        if (isAdmin) {
            payment = paymentRepository.findById(paymentId)
                    .orElseThrow(() -> new ResourceNotFoundException("Payment", "id", paymentId));
        } else {
            payment = paymentRepository.findByIdAndUserId(paymentId, userId)
                    .orElseThrow(() -> new ResourceNotFoundException("Payment", "id", paymentId));
        }
        return paymentMapper.toResponse(payment);
    }

    @Override
    public PaymentResponse getPaymentByBookingId(String bookingId, String userId, boolean isAdmin) {
        log.debug("Fetching payment by booking ID: {} (user: {}, isAdmin: {})", bookingId, userId, isAdmin);
        Payment payment;
        if (isAdmin) {
            payment = paymentRepository.findByBookingId(bookingId).stream()
                    .findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException("Payment", "bookingId", bookingId));
        } else {
            payment = paymentRepository.findByBookingIdAndUserId(bookingId, userId)
                    .orElseThrow(() -> new ResourceNotFoundException("Payment", "bookingId", bookingId));
        }
        return paymentMapper.toResponse(payment);
    }
}
