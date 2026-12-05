package com.smarttravel.modules.payment.refund.service;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import com.smarttravel.modules.booking.model.Booking;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RefundServiceTest {

    @Mock
    private RefundRepository refundRepository;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private HotelBookingRepository hotelBookingRepository;

    @Mock
    private RefundEligibilityService refundEligibilityService;

    @Spy
    private RefundStateMachine refundStateMachine = new RefundStateMachine();

    @Mock
    private RazorpayPaymentGateway razorpayPaymentGateway;

    @Mock
    private NotificationService notificationService;

    @InjectMocks
    private RefundServiceImpl refundService;

    private Payment testPayment;
    private Booking testBooking;
    private final AtomicReference<Refund> savedRefund = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        testPayment = Payment.builder()
                .id("pay-1")
                .bookingId("book-1")
                .razorpayPaymentId("pay_rzp_123")
                .amount(BigDecimal.valueOf(5190.00))
                .amountPaise(519000L)
                .currency("INR")
                .paymentStatus(PaymentStatus.VERIFIED)
                .build();

        testBooking = Booking.builder()
                .id("book-1")
                .bookingReference("ST8K4P")
                .userId("user-1")
                .flightId("flight-1")
                .build();
    }

    @Test
    @DisplayName("Should successfully process refund through payment gateway abstraction")
    void shouldProcessRefundSuccessfully() {
        RefundEligibilityResponse eligibility = RefundEligibilityResponse.builder()
                .paymentId("pay-1")
                .bookingId("book-1")
                .eligible(true)
                .refundableAmount(BigDecimal.valueOf(5190.00))
                .refundableAmountPaise(519000L)
                .build();

        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(bookingRepository.findById("book-1")).thenReturn(Optional.of(testBooking));
        when(refundEligibilityService.checkPaymentRefundEligibility("pay-1", RefundReason.FLIGHT_CANCELLED))
                .thenReturn(eligibility);
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> {
            Refund r = i.getArgument(0);
            if (r.getId() == null) r.setId("rfnd-1");
            return r;
        });
        when(razorpayPaymentGateway.refundPayment(eq("pay_rzp_123"), eq(519000L), eq("FLIGHT_CANCELLED"), anyString()))
                .thenReturn(RazorpayRefundDto.builder().id("rfnd_gw_999").amount(519000L).status("processed").build());

        RefundResponse res = refundService.processRefund("pay-1", new RefundProcessRequest(RefundReason.FLIGHT_CANCELLED, "Flight cancelled"), "admin@smarttravel.com");

        assertThat(res).isNotNull();
        assertThat(res.getStatus()).isEqualTo(RefundStatus.COMPLETED);
        assertThat(res.getGatewayRefundId()).isEqualTo("rfnd_gw_999");
        assertThat(res.getAmount()).isEqualByComparingTo(BigDecimal.valueOf(5190.00));

        verify(notificationService).sendNotification(any());
    }

    @Test
    @DisplayName("Pending provider refund stays PROCESSING and is not reported as completed")
    void pendingProviderRefundRemainsProcessing() {
        RefundEligibilityResponse eligibility = RefundEligibilityResponse.builder()
                .paymentId("pay-1")
                .bookingId("book-1")
                .eligible(true)
                .refundableAmount(BigDecimal.valueOf(5190.00))
                .refundableAmountPaise(519000L)
                .build();
        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(bookingRepository.findById("book-1")).thenReturn(Optional.of(testBooking));
        when(refundEligibilityService.checkPaymentRefundEligibility("pay-1", RefundReason.FLIGHT_CANCELLED))
                .thenReturn(eligibility);
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> {
            Refund r = i.getArgument(0);
            if (r.getId() == null) r.setId("rfnd-pending-1");
            return r;
        });
        when(razorpayPaymentGateway.refundPayment(
                eq("pay_rzp_123"), eq(519000L), eq("FLIGHT_CANCELLED"), anyString()
        )).thenReturn(RazorpayRefundDto.builder()
                .id("rfnd_gw_pending")
                .paymentId("pay_rzp_123")
                .amount(519000L)
                .status("pending")
                .build());

        RefundResponse res = refundService.processRefund(
                "pay-1",
                new RefundProcessRequest(RefundReason.FLIGHT_CANCELLED, "Flight cancelled"),
                "admin@smarttravel.com"
        );

        assertThat(res.getStatus()).isEqualTo(RefundStatus.PROCESSING);
        assertThat(res.getGatewayRefundId()).isEqualTo("rfnd_gw_pending");
        verify(notificationService, never()).sendNotification(any());
    }

    @Test
    @DisplayName("Uncertain provider response keeps original refund and reuses the same idempotency key")
    void uncertainRefundRetryReusesPersistedIdempotencyKey() {
        RefundEligibilityResponse eligible = RefundEligibilityResponse.builder()
                .paymentId("pay-1")
                .bookingId("book-1")
                .eligible(true)
                .refundableAmount(BigDecimal.valueOf(5190.00))
                .refundableAmountPaise(519000L)
                .build();
        RefundEligibilityResponse inProgress = RefundEligibilityResponse.builder()
                .paymentId("pay-1")
                .bookingId("book-1")
                .eligible(false)
                .alreadyRefunded(true)
                .existingRefundId("rfnd-retry-1")
                .reason("Refund already initiated")
                .build();

        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(bookingRepository.findById("book-1")).thenReturn(Optional.of(testBooking));
        when(refundEligibilityService.checkPaymentRefundEligibility("pay-1", RefundReason.FLIGHT_CANCELLED))
                .thenReturn(eligible, inProgress);
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> {
            Refund r = i.getArgument(0);
            r.setId("rfnd-retry-1");
            savedRefund.set(r);
            return r;
        });
        when(refundRepository.findById("rfnd-retry-1")).thenAnswer(i -> Optional.ofNullable(savedRefund.get()));
        when(refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc("pay-1"))
                .thenAnswer(i -> Optional.ofNullable(savedRefund.get()));
        org.mockito.ArgumentCaptor<String> idempotencyKey = org.mockito.ArgumentCaptor.forClass(String.class);
        when(razorpayPaymentGateway.refundPayment(
                eq("pay_rzp_123"), eq(519000L), eq("FLIGHT_CANCELLED"), anyString()
        )).thenThrow(new RuntimeException("network timeout"))
         .thenReturn(RazorpayRefundDto.builder()
                .id("rfnd_gw_retry")
                .paymentId("pay_rzp_123")
                .amount(519000L)
                .status("processed")
                .build());

        RefundResponse first = refundService.processRefund(
                "pay-1",
                new RefundProcessRequest(RefundReason.FLIGHT_CANCELLED, "Flight cancelled"),
                "admin@smarttravel.com"
        );
        assertThat(first.getStatus()).isEqualTo(RefundStatus.PROCESSING);

        Refund persisted = refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc("pay-1").orElseThrow();

        RefundResponse second = refundService.processRefund(
                "pay-1",
                new RefundProcessRequest(RefundReason.FLIGHT_CANCELLED, "Flight cancelled"),
                "admin@smarttravel.com"
        );
        verify(razorpayPaymentGateway, times(2)).refundPayment(
                eq("pay_rzp_123"), eq(519000L), eq("FLIGHT_CANCELLED"), idempotencyKey.capture()
        );
        assertThat(idempotencyKey.getAllValues()).hasSize(2).containsOnly(persisted.getRefundNumber());
        assertThat(second.getStatus()).isEqualTo(RefundStatus.COMPLETED);
        verify(notificationService).sendNotification(any());
    }

    @Test
    @DisplayName("Final processed webhook completes a pending refund and notifies its owner")
    void processedRefundWebhookCompletesAndNotifies() {
        Refund pending = Refund.builder()
                .id("refund-1")
                .refundNumber("RF-123456789ABC")
                .paymentId("pay-1")
                .razorpayPaymentId("pay_rzp_123")
                .bookingId("book-1")
                .userId("user-1")
                .amount(BigDecimal.valueOf(5190.00))
                .amountPaise(519000L)
                .status(RefundStatus.PROCESSING)
                .gatewayRefundId("rfnd_gateway_1")
                .build();
        when(refundRepository.findByGatewayRefundId("rfnd_gateway_1")).thenReturn(Optional.of(pending));
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> i.getArgument(0));
        when(bookingRepository.findById("book-1")).thenReturn(Optional.of(testBooking));

        RefundResponse result = refundService.applyGatewayRefundStatus("rfnd_gateway_1", "processed");

        assertThat(result.getStatus()).isEqualTo(RefundStatus.COMPLETED);
        assertThat(result.getFailureReason()).isNull();
        assertThat(result.getCompletedAt()).isNotNull();
        verify(notificationService).sendNotification(any());
    }

    @Test
    @DisplayName("Final reversed webhook does not mark a refund completed")
    void reversedRefundWebhookUsesDistinctTerminalState() {
        Refund pending = Refund.builder()
                .id("refund-2")
                .refundNumber("RF-ABCDEFGHIJKL")
                .paymentId("pay-1")
                .razorpayPaymentId("pay_rzp_123")
                .bookingId("book-1")
                .userId("user-1")
                .amount(BigDecimal.valueOf(5190.00))
                .amountPaise(519000L)
                .status(RefundStatus.PROCESSING)
                .gatewayRefundId("rfnd_gateway_2")
                .build();
        when(refundRepository.findByGatewayRefundId("rfnd_gateway_2")).thenReturn(Optional.of(pending));
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> i.getArgument(0));

        RefundResponse result = refundService.applyGatewayRefundStatus("rfnd_gateway_2", "reversed");

        assertThat(result.getStatus()).isEqualTo(RefundStatus.REVERSED);
        assertThat(result.getFailureReason()).contains("reversed");
        verify(notificationService, never()).sendNotification(any());
    }

    @Test
    @DisplayName("Demo flight refund stays REQUESTED and never calls Razorpay")
    void demoFlightRefundUsesPersistedSimulation() {
        testPayment.setPaymentMethod(PaymentMethod.DEMO);
        RefundEligibilityResponse eligibility = RefundEligibilityResponse.builder()
                .paymentId("pay-1")
                .bookingId("book-1")
                .eligible(true)
                .refundableAmount(new BigDecimal("5190.00"))
                .refundableAmountPaise(519000L)
                .build();

        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(bookingRepository.findById("book-1")).thenReturn(Optional.of(testBooking));
        when(refundEligibilityService.checkPaymentRefundEligibility("pay-1", RefundReason.FLIGHT_CANCELLED))
                .thenReturn(eligibility);
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> {
            Refund refund = i.getArgument(0);
            refund.setId("demo-flight-refund");
            return refund;
        });

        RefundResponse result = refundService.processRefund(
                "pay-1",
                new RefundProcessRequest(RefundReason.FLIGHT_CANCELLED, "Demo flight cancellation"),
                "user-1"
        );

        assertThat(result.getStatus()).isEqualTo(RefundStatus.REQUESTED);
        assertThat(result.getGatewayRefundId()).isNull();
        assertThat(result.getRequestedAt()).isNotNull();
        verify(razorpayPaymentGateway, never()).refundPayment(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Missing refund for an already-cancelled booking is recovered using its original cancellation time")
    void ensureRefundForCancelledBookingRecoversMissingRecord() {
        Instant cancelledAt = Instant.parse("2026-12-01T10:00:00Z");
        testBooking.setStatus(BookingStatus.CANCELLED);
        testBooking.setCancelledAt(cancelledAt);
        testBooking.setCancellationReason("Customer request");
        testPayment.setPaymentMethod(PaymentMethod.DEMO);

        RefundEligibilityResponse eligibility = RefundEligibilityResponse.builder()
                .paymentId("pay-1")
                .bookingId("book-1")
                .eligible(true)
                .refundableAmount(new BigDecimal("5190.00"))
                .refundableAmountPaise(519000L)
                .build();

        when(bookingRepository.findByIdAndUserId("book-1", "user-1")).thenReturn(Optional.of(testBooking));
        when(refundRepository.findFirstByBookingIdOrderByCreatedAtDesc("book-1")).thenReturn(Optional.empty());
        when(paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc("book-1")).thenReturn(Optional.of(testPayment));
        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(bookingRepository.findById("book-1")).thenReturn(Optional.of(testBooking));
        when(refundEligibilityService.checkPaymentRefundEligibility("pay-1", RefundReason.CUSTOMER_CANCELLATION, cancelledAt))
                .thenReturn(eligibility);
        when(refundRepository.save(any(Refund.class))).thenAnswer(invocation -> {
            Refund refund = invocation.getArgument(0);
            refund.setId("recovered-refund");
            return refund;
        });

        RefundResponse result = refundService.ensureRefundForCancelledBooking("book-1", "user-1", false);

        assertThat(result.getId()).isEqualTo("recovered-refund");
        assertThat(result.getStatus()).isEqualTo(RefundStatus.REQUESTED);
        assertThat(result.getAmount()).isEqualByComparingTo("5190.00");
        verify(refundEligibilityService).checkPaymentRefundEligibility(
                "pay-1", RefundReason.CUSTOMER_CANCELLATION, cancelledAt);
        verify(refundEligibilityService, never()).checkPaymentRefundEligibility(
                "pay-1", RefundReason.CUSTOMER_CANCELLATION);
        verify(razorpayPaymentGateway, never()).refundPayment(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Refund recovery returns an existing refund without creating a duplicate")
    void ensureRefundForCancelledBookingReturnsExistingRecord() {
        testBooking.setStatus(BookingStatus.CANCELLED);
        Refund existing = Refund.builder()
                .id("already-created-refund")
                .refundNumber("RF-EXISTING123")
                .bookingId("book-1")
                .userId("user-1")
                .paymentId("pay-1")
                .amount(new BigDecimal("5190.00"))
                .status(RefundStatus.PROCESSING)
                .build();
        when(bookingRepository.findByIdAndUserId("book-1", "user-1")).thenReturn(Optional.of(testBooking));
        when(refundRepository.findFirstByBookingIdOrderByCreatedAtDesc("book-1")).thenReturn(Optional.of(existing));

        RefundResponse result = refundService.ensureRefundForCancelledBooking("book-1", "user-1", false);

        assertThat(result.getId()).isEqualTo("already-created-refund");
        assertThat(result.getStatus()).isEqualTo(RefundStatus.PROCESSING);
        verifyNoInteractions(paymentRepository);
        verify(razorpayPaymentGateway, never()).refundPayment(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Refund recovery rejects a booking that is not cancelled")
    void ensureRefundForCancelledBookingRejectsActiveBooking() {
        testBooking.setStatus(BookingStatus.CONFIRMED);
        when(bookingRepository.findByIdAndUserId("book-1", "user-1")).thenReturn(Optional.of(testBooking));

        assertThatThrownBy(() -> refundService.ensureRefundForCancelledBooking("book-1", "user-1", false))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("cancelled");
        verifyNoInteractions(paymentRepository);
        verifyNoInteractions(refundRepository);
    }

    @Test
    @DisplayName("Demo hotel refund is persisted with server supplied amount and no gateway call")
    void demoHotelRefundIsPersistedWithoutGateway() {
        testPayment.setBookingId("hotel-1");
        testPayment.setBookingReference("HTL-123ABC");
        testPayment.setPaymentMethod(PaymentMethod.DEMO);
        when(paymentRepository.findByIdAndUserId("pay-1", "user-1")).thenReturn(Optional.of(testPayment));
        when(refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc("pay-1")).thenReturn(Optional.empty());
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> {
            Refund refund = i.getArgument(0);
            refund.setId("demo-hotel-refund");
            return refund;
        });

        RefundResponse result = refundService.processDemoHotelRefund(
                "pay-1", "hotel-1", "HTL-123ABC", "user-1",
                new BigDecimal("2500.00"), "Traveler requested cancellation"
        );

        assertThat(result.getStatus()).isEqualTo(RefundStatus.REQUESTED);
        assertThat(result.getBookingReference()).isEqualTo("HTL-123ABC");
        assertThat(result.getAmount()).isEqualByComparingTo("2500.00");
        assertThat(result.getAmountPaise()).isEqualTo(250000L);
        verify(razorpayPaymentGateway, never()).refundPayment(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Admin retry returns an existing demo hotel refund when no flight booking exists")
    void adminRetryReturnsExistingDemoHotelRefund() {
        testPayment.setBookingId("hotel-1");
        testPayment.setBookingReference("HTL-123ABC");
        testPayment.setPaymentMethod(PaymentMethod.DEMO);
        Refund existing = Refund.builder()
                .id("demo-hotel-existing")
                .refundNumber("RF-DEMOHOTEL123")
                .paymentId("pay-1")
                .bookingId("hotel-1")
                .bookingReference("HTL-123ABC")
                .userId("user-1")
                .amount(new BigDecimal("2500.00"))
                .amountPaise(250000L)
                .status(RefundStatus.REQUESTED)
                .requestedAt(Instant.now())
                .build();

        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc("pay-1"))
                .thenReturn(Optional.of(existing));

        RefundResponse result = refundService.processRefund(
                "pay-1",
                new RefundProcessRequest(RefundReason.CUSTOMER_CANCELLATION, "Admin retry"),
                "admin@smarttravel.com"
        );

        assertThat(result.getId()).isEqualTo("demo-hotel-existing");
        assertThat(result.getStatus()).isEqualTo(RefundStatus.REQUESTED);
        verify(bookingRepository).findById("hotel-1");
        verify(razorpayPaymentGateway, never()).refundPayment(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Demo hotel idempotency does not return a refund linked to a different booking or owner")
    void demoHotelRefundRejectsMismatchedExistingRecord() {
        testPayment.setBookingId("hotel-1");
        testPayment.setBookingReference("HTL-123ABC");
        testPayment.setPaymentMethod(PaymentMethod.DEMO);
        when(paymentRepository.findByIdAndUserId("pay-1", "user-1")).thenReturn(Optional.of(testPayment));
        when(refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc("pay-1")).thenReturn(Optional.of(
                Refund.builder()
                        .id("other-booking-refund")
                        .refundNumber("RF-OTHER123456")
                        .paymentId("pay-1")
                        .bookingId("another-hotel")
                        .bookingReference("HTL-OTHER")
                        .userId("another-user")
                        .amount(new BigDecimal("2500.00"))
                        .amountPaise(250000L)
                        .status(RefundStatus.REQUESTED)
                        .build()));

        assertThatThrownBy(() -> refundService.processDemoHotelRefund(
                "pay-1", "hotel-1", "HTL-123ABC", "user-1",
                new BigDecimal("2500.00"), "Retry"))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(refundRepository, never()).save(any(Refund.class));
        verify(razorpayPaymentGateway, never()).refundPayment(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Demo hotel refund rejects amounts greater than the captured payment")
    void demoHotelRefundRejectsAmountAbovePayment() {
        testPayment.setBookingId("hotel-1");
        testPayment.setBookingReference("HTL-123ABC");
        testPayment.setPaymentMethod(PaymentMethod.DEMO);
        when(paymentRepository.findByIdAndUserId("pay-1", "user-1")).thenReturn(Optional.of(testPayment));

        assertThatThrownBy(() -> refundService.processDemoHotelRefund(
                "pay-1", "hotel-1", "HTL-123ABC", "user-1",
                new BigDecimal("5190.01"), "Traveler requested cancellation"
        )).isInstanceOf(BadRequestException.class)
          .hasMessageContaining("cannot exceed");
        verify(refundRepository, never()).save(any(Refund.class));
        verify(razorpayPaymentGateway, never()).refundPayment(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Demo refund scheduler persists processing and completion after their elapsed-time thresholds")
    void demoRefundSchedulerPersistsBothLifecycleTransitions() {
        testPayment.setPaymentMethod(PaymentMethod.DEMO);
        Refund pending = Refund.builder()
                .id("demo-scheduled-refund")
                .refundNumber("RF-DEMO12345678")
                .paymentId("pay-1")
                .bookingId("book-1")
                .userId("user-1")
                .amount(new BigDecimal("5190.00"))
                .amountPaise(519000L)
                .status(RefundStatus.REQUESTED)
                .requestedAt(Instant.now().minus(2, ChronoUnit.MINUTES))
                .build();

        when(refundRepository.findByStatusIn(anyList())).thenReturn(List.of(pending));
        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> i.getArgument(0));

        refundService.advanceDemoRefundLifecycle();
        assertThat(pending.getStatus()).isEqualTo(RefundStatus.PROCESSING);
        assertThat(pending.getProcessedAt()).isNotNull();
        assertThat(pending.getCompletedAt()).isNull();

        pending.setRequestedAt(Instant.now().minus(4, ChronoUnit.MINUTES));
        refundService.advanceDemoRefundLifecycle();
        assertThat(pending.getStatus()).isEqualTo(RefundStatus.COMPLETED);
        assertThat(pending.getCompletedAt()).isNotNull();
        verify(razorpayPaymentGateway, never()).refundPayment(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Should reject refund when not eligible")
    void shouldRejectIneligibleRefund() {
        RefundEligibilityResponse eligibility = RefundEligibilityResponse.builder()
                .paymentId("pay-1")
                .eligible(false)
                .reason("Payment not captured")
                .build();

        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(bookingRepository.findById("book-1")).thenReturn(Optional.of(testBooking));
        when(refundEligibilityService.checkPaymentRefundEligibility("pay-1", RefundReason.FLIGHT_CANCELLED))
                .thenReturn(eligibility);

        assertThatThrownBy(() -> refundService.processRefund("pay-1", new RefundProcessRequest(RefundReason.FLIGHT_CANCELLED, "Flight cancelled"), "admin@smarttravel.com"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Payment is not eligible for refund");
    }

    @Test
    @DisplayName("Should process Razorpay hotel refund using saved cancellation amount")
    void shouldProcessRazorpayHotelRefundUsingSavedCancelledAmount() {
        Payment hotelPayment = Payment.builder()
                .id("pay-hotel-1")
                .bookingId("hbk-1")
                .bookingReference("HTL-999XYZ")
                .userId("user-1")
                .razorpayPaymentId("pay_rzp_hotel_1")
                .amount(new BigDecimal("4000.00"))
                .amountPaise(400000L)
                .currency("INR")
                .paymentMethod(PaymentMethod.RAZORPAY)
                .paymentStatus(PaymentStatus.VERIFIED)
                .build();
        HotelBooking hotelBooking = HotelBooking.builder()
                .id("hbk-1")
                .bookingReference("HTL-999XYZ")
                .userId("user-1")
                .totalAmount(new BigDecimal("4000.00"))
                .refundAmount(new BigDecimal("2000.00"))
                .status(BookingStatus.CANCELLED)
                .cancellationReason("Plan changed")
                .build();

        when(paymentRepository.findById("pay-hotel-1")).thenReturn(Optional.of(hotelPayment));
        when(bookingRepository.findById("hbk-1")).thenReturn(Optional.empty());
        when(hotelBookingRepository.findById("hbk-1")).thenReturn(Optional.of(hotelBooking));
        when(refundRepository.findFirstByPaymentIdOrderByCreatedAtDesc("pay-hotel-1")).thenReturn(Optional.empty());
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> i.getArgument(0));
        when(razorpayPaymentGateway.refundPayment(eq("pay_rzp_hotel_1"), eq(200000L), anyString(), anyString()))
                .thenReturn(RazorpayRefundDto.builder()
                        .id("rfnd_hotel_1")
                        .paymentId("pay_rzp_hotel_1")
                        .amount(200000L)
                        .status("processed")
                        .build());

        RefundResponse response = refundService.processRefund(
                "pay-hotel-1",
                new RefundProcessRequest(RefundReason.CUSTOMER_CANCELLATION, "Plan changed"),
                "user-1");

        assertThat(response.getStatus()).isEqualTo(RefundStatus.COMPLETED);
        assertThat(response.getAmount()).isEqualByComparingTo(new BigDecimal("2000.00"));
        assertThat(response.getAmountPaise()).isEqualTo(200000L);
        verify(razorpayPaymentGateway).refundPayment(eq("pay_rzp_hotel_1"), eq(200000L), anyString(), anyString());
    }

    @Test
    @DisplayName("Should send notification when demo refund completes and safely reject null userId on lookup")
    void shouldNotifyOnDemoCompletionAndSafelyHandleNullRefundUserId() {
        Refund pending = Refund.builder()
                .id("ref-demo-1")
                .refundNumber("RF-DEMO1")
                .paymentId("pay-1")
                .bookingId("book-1")
                .bookingReference("PNR123")
                .userId("user-1")
                .amount(new BigDecimal("1000.00"))
                .amountPaise(100000L)
                .status(RefundStatus.PROCESSING)
                .requestedAt(Instant.now().minus(4, ChronoUnit.MINUTES))
                .build();
        testPayment.setPaymentMethod(PaymentMethod.DEMO);

        when(refundRepository.findByStatusIn(anyList())).thenReturn(List.of(pending));
        when(paymentRepository.findById("pay-1")).thenReturn(Optional.of(testPayment));
        when(bookingRepository.findById("book-1")).thenReturn(Optional.of(testBooking));
        when(refundRepository.save(any(Refund.class))).thenAnswer(i -> i.getArgument(0));

        refundService.advanceDemoRefundLifecycle();

        assertThat(pending.getStatus()).isEqualTo(RefundStatus.COMPLETED);
        verify(notificationService).sendNotification(any());

        Refund nullUserRefund = Refund.builder().id("ref-null").userId(null).build();
        when(refundRepository.findById("ref-null")).thenReturn(Optional.of(nullUserRefund));
        assertThatThrownBy(() -> refundService.getRefundById("ref-null", "user-1", false))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
