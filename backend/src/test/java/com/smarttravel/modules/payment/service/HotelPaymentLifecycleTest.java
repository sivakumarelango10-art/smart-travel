package com.smarttravel.modules.payment.service;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ConflictException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.booking.service.BookingStateMachine;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
import com.smarttravel.modules.notification.dto.NotificationSendRequest;
import com.smarttravel.modules.notification.model.NotificationType;
import com.smarttravel.modules.notification.service.NotificationService;
import com.smarttravel.modules.payment.config.RazorpayProperties;
import com.smarttravel.modules.payment.dto.PaymentOrderCreateRequest;
import com.smarttravel.modules.payment.dto.PaymentOrderResponse;
import com.smarttravel.modules.payment.dto.PaymentResponse;
import com.smarttravel.modules.payment.dto.PaymentVerificationRequest;
import com.smarttravel.modules.payment.gateway.RazorpayPaymentGateway;
import com.smarttravel.modules.payment.gateway.dto.RazorpayOrderDto;
import com.smarttravel.modules.payment.mapper.PaymentMapper;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.model.PaymentStatus;
import com.smarttravel.modules.payment.repository.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HotelPaymentLifecycleTest {

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private BookingRepository bookingRepository;
    @Mock
    private HotelBookingRepository hotelBookingRepository;
    @Mock
    private RazorpayPaymentGateway razorpayGateway;
    @Mock
    private NotificationService notificationService;

    private PaymentServiceImpl paymentService;
    private PaymentReconciliationServiceImpl reconciliationService;
    private HotelBooking pendingHotelBooking;

    @BeforeEach
    void setUp() {
        PaymentStateMachine paymentStateMachine = new PaymentStateMachine();
        BookingStateMachine bookingStateMachine = new BookingStateMachine();
        PaymentMapper paymentMapper = new PaymentMapper();
        RazorpayProperties razorpayProperties = new RazorpayProperties(true, "rzp_test_dummyKey", "dummy_secret_key", "INR");

        paymentService = new PaymentServiceImpl(
                paymentRepository, bookingRepository, razorpayGateway,
                paymentStateMachine, bookingStateMachine, paymentMapper, razorpayProperties,
                null, null, hotelBookingRepository, null, notificationService
        );

        reconciliationService = new PaymentReconciliationServiceImpl(
                paymentRepository, bookingRepository, paymentStateMachine, bookingStateMachine,
                null, null, null, hotelBookingRepository, notificationService
        );

        pendingHotelBooking = HotelBooking.builder()
                .id("hbk-101")
                .bookingReference("HTL-PAY101")
                .userId("user-alice")
                .userEmail("alice@smarttravel.com")
                .primaryGuestEmail("alice@smarttravel.com")
                .hotelId("htl-1")
                .hotelName("The Grand Palace")
                .roomTypeId("rm-deluxe")
                .roomTypeName("Deluxe Suite")
                .checkInDate(LocalDate.now().plusDays(10))
                .checkOutDate(LocalDate.now().plusDays(12))
                .totalAmount(new BigDecimal("22400.00"))
                .currency("INR")
                .status(BookingStatus.PENDING)
                .paymentStatus("PENDING")
                .expiresAt(Instant.now().plusSeconds(900))
                .build();
    }

    @Test
    @DisplayName("Hotel Payment Order Creation calculates authoritative server amount and stores order link")
    void testCreatePaymentOrderForHotelBooking_Success() {
        when(bookingRepository.findById("hbk-101")).thenReturn(Optional.empty());
        when(bookingRepository.findByBookingReference("HBK-101")).thenReturn(Optional.empty());
        when(hotelBookingRepository.findById("hbk-101")).thenReturn(Optional.of(pendingHotelBooking));
        when(paymentRepository.findFirstByBookingIdAndPaymentStatusIn(eq("hbk-101"), any())).thenReturn(Optional.empty());
        when(razorpayGateway.createOrder(eq("HTL-PAY101"), eq(2240000L), eq("INR"), anyMap()))
                .thenReturn(new RazorpayOrderDto("order_htl_001", 2240000L, "INR", "HTL-PAY101", "created"));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            p.setId("pay-h-1");
            return p;
        });
        when(hotelBookingRepository.save(any(HotelBooking.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentOrderResponse response = paymentService.createPaymentOrder(
                PaymentOrderCreateRequest.builder().bookingId("hbk-101").notes("Hotel stay").build(),
                "user-alice",
                "alice@smarttravel.com"
        );

        assertThat(response.getRazorpayOrderId()).isEqualTo("order_htl_001");
        assertThat(response.getAmount()).isEqualTo(2240000L);
        assertThat(pendingHotelBooking.getRazorpayOrderId()).isEqualTo("order_htl_001");
        assertThat(pendingHotelBooking.getPaymentStatus()).isEqualTo("ORDER_CREATED");
    }

    @Test
    @DisplayName("Hotel Payment Order Creation enforces ownership and rejects expired/cancelled holds")
    void testCreatePaymentOrderForHotelBooking_SecurityAndStateGuards() {
        when(bookingRepository.findById("hbk-101")).thenReturn(Optional.empty());
        when(bookingRepository.findByBookingReference("HBK-101")).thenReturn(Optional.empty());
        when(hotelBookingRepository.findById("hbk-101")).thenReturn(Optional.of(pendingHotelBooking));

        // Non-owner rejected with 404
        assertThatThrownBy(() -> paymentService.createPaymentOrder(
                PaymentOrderCreateRequest.builder().bookingId("hbk-101").build(), "user-mallory", "m@x.com"))
                .isInstanceOf(ResourceNotFoundException.class);

        // Cancelled booking rejected with 409
        pendingHotelBooking.setStatus(BookingStatus.CANCELLED);
        assertThatThrownBy(() -> paymentService.createPaymentOrder(
                PaymentOrderCreateRequest.builder().bookingId("hbk-101").build(), "user-alice", "alice@smarttravel.com"))
                .isInstanceOf(ConflictException.class);

        // Expired timestamp rejected with 409
        pendingHotelBooking.setStatus(BookingStatus.PENDING);
        pendingHotelBooking.setExpiresAt(Instant.now().minusSeconds(60));
        assertThatThrownBy(() -> paymentService.createPaymentOrder(
                PaymentOrderCreateRequest.builder().bookingId("hbk-101").build(), "user-alice", "alice@smarttravel.com"))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("Hotel demo payment confirms only the owned pending reservation")
    void testCompleteDemoHotelPayment_ConfirmsBooking() {
        org.springframework.test.util.ReflectionTestUtils.setField(paymentService, "demoPaymentsEnabled", true);
        when(bookingRepository.findById("hbk-101")).thenReturn(Optional.empty());
        when(bookingRepository.findByBookingReference("HBK-101")).thenReturn(Optional.empty());
        when(hotelBookingRepository.findById("hbk-101")).thenReturn(Optional.of(pendingHotelBooking));
        when(paymentRepository.findFirstByBookingIdAndPaymentStatusIn(eq("hbk-101"), any()))
                .thenReturn(Optional.empty());
        when(hotelBookingRepository.save(any(HotelBooking.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment payment = inv.getArgument(0);
            payment.setId("demo-hotel-payment");
            return payment;
        });

        PaymentResponse response = paymentService.completeDemoPayment(
                "hbk-101", "user-alice", "alice@smarttravel.com");

        assertThat(response.getPaymentStatus()).isEqualTo(PaymentStatus.VERIFIED);
        assertThat(response.getPaymentMethod()).isEqualTo(com.smarttravel.modules.payment.model.PaymentMethod.DEMO);
        assertThat(pendingHotelBooking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(pendingHotelBooking.getPaymentStatus()).isEqualTo("PAID");
        verify(hotelBookingRepository).save(pendingHotelBooking);
        verify(razorpayGateway, never()).createOrder(anyString(), anyLong(), anyString(), anyMap());
    }

    @Test
    @DisplayName("Hotel Verify Payment transitions booking to CONFIRMED, marks PAID, and dispatches notification")
    void testVerifyHotelPayment_ConfirmsBooking() {
        Payment orderPayment = Payment.builder()
                .id("pay-h-1")
                .bookingId("hbk-101")
                .bookingReference("HTL-PAY101")
                .userId("user-alice")
                .razorpayOrderId("order_htl_001")
                .amount(new BigDecimal("22400.00"))
                .amountPaise(2240000L)
                .currency("INR")
                .paymentStatus(PaymentStatus.ORDER_CREATED)
                .build();

        when(paymentRepository.findByRazorpayOrderId("order_htl_001")).thenReturn(Optional.of(orderPayment));
        when(bookingRepository.findById("hbk-101")).thenReturn(Optional.empty());
        when(hotelBookingRepository.findById("hbk-101")).thenReturn(Optional.of(pendingHotelBooking));
        when(razorpayGateway.verifyPaymentSignature("order_htl_001", "pay_rzp_ok", "valid_hmac")).thenReturn(true);
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(hotelBookingRepository.save(any(HotelBooking.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentResponse res = paymentService.verifyPayment(
                new PaymentVerificationRequest("order_htl_001", "pay_rzp_ok", "valid_hmac"),
                "user-alice", "alice@smarttravel.com"
        );

        assertThat(res.getPaymentStatus()).isEqualTo(PaymentStatus.VERIFIED);
        assertThat(pendingHotelBooking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(pendingHotelBooking.getPaymentStatus()).isEqualTo("PAID");
        assertThat(pendingHotelBooking.getPaymentId()).isEqualTo("pay_rzp_ok");

        ArgumentCaptor<NotificationSendRequest> notifCaptor = ArgumentCaptor.forClass(NotificationSendRequest.class);
        verify(notificationService).sendNotification(notifCaptor.capture());
        assertThat(notifCaptor.getValue().getNotificationType()).isEqualTo(NotificationType.HOTEL_BOOKING_CONFIRMED);
        assertThat(notifCaptor.getValue().getEventId()).isEqualTo("hotel_conf_hbk-101");
    }

    @Test
    @DisplayName("Hotel Verify Payment rejects tampered signature, preserves PENDING for retry, then confirms on retry")
    void testVerifyHotelPayment_InvalidSignatureThenRetrySuccess() {
        Payment orderPayment = Payment.builder()
                .id("pay-h-1")
                .bookingId("hbk-101")
                .bookingReference("HTL-PAY101")
                .userId("user-alice")
                .razorpayOrderId("order_htl_001")
                .paymentStatus(PaymentStatus.ORDER_CREATED)
                .build();

        when(paymentRepository.findByRazorpayOrderId("order_htl_001")).thenReturn(Optional.of(orderPayment));
        when(bookingRepository.findById("hbk-101")).thenReturn(Optional.empty());
        when(hotelBookingRepository.findById("hbk-101")).thenReturn(Optional.of(pendingHotelBooking));
        when(razorpayGateway.verifyPaymentSignature("order_htl_001", "pay_bad", "bad_sig")).thenReturn(false);
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(hotelBookingRepository.save(any(HotelBooking.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> paymentService.verifyPayment(
                new PaymentVerificationRequest("order_htl_001", "pay_bad", "bad_sig"),
                "user-alice", "alice@smarttravel.com"))
                .isInstanceOf(BadRequestException.class);

        assertThat(orderPayment.getPaymentStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(pendingHotelBooking.getStatus()).isEqualTo(BookingStatus.PENDING);
        assertThat(pendingHotelBooking.getPaymentStatus()).isEqualTo("FAILED");

        // Retry with valid signature succeeds cleanly
        when(razorpayGateway.verifyPaymentSignature("order_htl_001", "pay_retry_ok", "good_sig")).thenReturn(true);
        PaymentResponse retryRes = paymentService.verifyPayment(
                new PaymentVerificationRequest("order_htl_001", "pay_retry_ok", "good_sig"),
                "user-alice", "alice@smarttravel.com");

        assertThat(retryRes.getPaymentStatus()).isEqualTo(PaymentStatus.VERIFIED);
        assertThat(pendingHotelBooking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(pendingHotelBooking.getPaymentStatus()).isEqualTo("PAID");
    }

    @Test
    @DisplayName("Hotel Webhook Reconciliation confirms booking idempotently and guards against late expired payments")
    void testReconcileHotelWebhookSuccessAndConflict() {
        Payment orderPayment = Payment.builder()
                .id("pay-h-1")
                .bookingId("hbk-101")
                .bookingReference("HTL-PAY101")
                .userId("user-alice")
                .razorpayOrderId("order_htl_001")
                .amountPaise(2240000L)
                .currency("INR")
                .paymentStatus(PaymentStatus.ORDER_CREATED)
                .build();

        when(paymentRepository.findByRazorpayOrderId("order_htl_001")).thenReturn(Optional.of(orderPayment));
        when(bookingRepository.findById("hbk-101")).thenReturn(Optional.empty());
        when(hotelBookingRepository.findById("hbk-101")).thenReturn(Optional.of(pendingHotelBooking));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(hotelBookingRepository.save(any(HotelBooking.class))).thenAnswer(inv -> inv.getArgument(0));

        Payment reconciled = reconciliationService.reconcilePaymentSuccess(
                "order_htl_001", "pay_wh_1", 2240000L, "INR", "payment.captured");
        assertThat(reconciled.getPaymentStatus()).isEqualTo(PaymentStatus.VERIFIED);
        assertThat(pendingHotelBooking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(pendingHotelBooking.getPaymentStatus()).isEqualTo("PAID");

        // Duplicate webhook call returns idempotent record without re-saving hotel booking
        Payment dup = reconciliationService.reconcilePaymentSuccess(
                "order_htl_001", "pay_wh_1", 2240000L, "INR", "order.paid");
        assertThat(dup.getPaymentStatus()).isEqualTo(PaymentStatus.VERIFIED);
        verify(hotelBookingRepository, times(1)).save(any(HotelBooking.class));

        // Late payment on EXPIRED booking flags conflict without confirming booking
        pendingHotelBooking.setStatus(BookingStatus.EXPIRED);
        orderPayment.setPaymentStatus(PaymentStatus.EXPIRED);
        Payment conflict = reconciliationService.reconcilePaymentSuccess(
                "order_htl_001", "pay_wh_late", 2240000L, "INR", "payment.captured");
        assertThat(conflict.getFailureReason()).contains("LATE_PAYMENT_CONFLICT");
        assertThat(pendingHotelBooking.getStatus()).isEqualTo(BookingStatus.EXPIRED);
        verify(notificationService, times(2)).sendNotification(any());
        verify(razorpayGateway, never()).createOrder(anyString(), anyLong(), anyString(), anyMap());
    }
}
