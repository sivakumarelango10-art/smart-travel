package com.smarttravel.modules.hotel.controller;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.hotel.dto.HotelBookingDto;
import com.smarttravel.modules.hotel.model.RoomCategory;
import com.smarttravel.modules.hotel.service.HotelBookingService;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.model.PaymentMethod;
import com.smarttravel.modules.payment.model.PaymentStatus;
import com.smarttravel.modules.payment.refund.dto.RefundResponse;
import com.smarttravel.modules.payment.refund.model.RefundStatus;
import com.smarttravel.modules.payment.refund.service.RefundService;
import com.smarttravel.modules.payment.repository.PaymentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HotelBookingControllerTest {

    @Mock
    private HotelBookingService hotelBookingService;

    @Mock
    private RefundService refundService;

    @Mock
    private PaymentRepository paymentRepository;

    private HotelBookingController controller;

    @BeforeEach
    void setUp() {
        controller = new HotelBookingController(hotelBookingService, refundService, paymentRepository);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user-1", null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Cancelled hotel refund recovery uses the persisted amount and is idempotent")
    void recoverMissingDemoHotelRefundFromPersistedCancellationAmount() {
        HotelBookingDto.HotelBookingResponse booking = cancelledBooking(new BigDecimal("1250.00"));
        Payment payment = Payment.builder()
                .id("payment-1")
                .bookingId("hotel-booking-1")
                .bookingReference("HTL-123ABC")
                .userId("user-1")
                .paymentMethod(PaymentMethod.DEMO)
                .paymentStatus(PaymentStatus.VERIFIED)
                .amount(new BigDecimal("2000.00"))
                .amountPaise(200000L)
                .build();
        RefundResponse refund = RefundResponse.builder()
                .id("refund-1")
                .refundNumber("RF-HOTEL123456")
                .bookingId("hotel-booking-1")
                .bookingReference("HTL-123ABC")
                .amount(new BigDecimal("1250.00"))
                .amountPaise(125000L)
                .status(RefundStatus.REQUESTED)
                .build();

        when(hotelBookingService.getBookingById("hotel-booking-1", "user-1")).thenReturn(booking);
        when(refundService.getRefundByBookingId("hotel-booking-1", "user-1", false))
                .thenThrow(new ResourceNotFoundException("Refund", "bookingId", "hotel-booking-1"));
        when(paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc("hotel-booking-1"))
                .thenReturn(Optional.of(payment));
        when(refundService.processDemoHotelRefund(
                "payment-1", "hotel-booking-1", "HTL-123ABC", "user-1",
                new BigDecimal("1250.00"), "Customer requested cancellation"))
                .thenReturn(refund);

        var response = controller.ensureRefundForBooking("hotel-booking-1", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(refundService).processDemoHotelRefund(
                "payment-1", "hotel-booking-1", "HTL-123ABC", "user-1",
                new BigDecimal("1250.00"), "Customer requested cancellation");
        verify(refundService, never()).processRefund(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("Hotel cancellation remains successful when refund persistence needs recovery")
    void cancellationDoesNotReturnFailureAfterBookingWasCancelled() {
        HotelBookingDto.HotelBookingResponse booking = cancelledBooking(new BigDecimal("1250.00"));
        Payment payment = Payment.builder()
                .id("payment-1")
                .bookingId("hotel-booking-1")
                .bookingReference("HTL-123ABC")
                .userId("user-1")
                .paymentMethod(PaymentMethod.DEMO)
                .paymentStatus(PaymentStatus.VERIFIED)
                .amount(new BigDecimal("2000.00"))
                .amountPaise(200000L)
                .build();
        when(hotelBookingService.cancelBooking("hotel-booking-1", "user-1", "Customer requested cancellation"))
                .thenReturn(booking);
        when(paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc("hotel-booking-1"))
                .thenReturn(Optional.of(payment));
        when(refundService.processDemoHotelRefund(anyString(), anyString(), anyString(), anyString(), any(), anyString()))
                .thenThrow(new BadRequestException("simulated refund storage failure"));

        var response = controller.cancelBooking(
                "hotel-booking-1",
                new HotelBookingDto.CancelHotelBookingRequest("Customer requested cancellation"),
                null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(hotelBookingService).cancelBooking("hotel-booking-1", "user-1", "Customer requested cancellation");
        verify(refundService).processDemoHotelRefund(anyString(), anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    @DisplayName("Hotel cancellation initiates Razorpay refund for verified Razorpay payments")
    void cancellationInitiatesRazorpayRefundForVerifiedRazorpayPayment() {
        HotelBookingDto.HotelBookingResponse booking = cancelledBooking(new BigDecimal("1250.00"));
        Payment payment = Payment.builder()
                .id("payment-rzp-1")
                .bookingId("hotel-booking-1")
                .bookingReference("HTL-123ABC")
                .userId("user-1")
                .paymentMethod(PaymentMethod.RAZORPAY)
                .paymentStatus(PaymentStatus.VERIFIED)
                .amount(new BigDecimal("2000.00"))
                .amountPaise(200000L)
                .build();
        when(hotelBookingService.cancelBooking("hotel-booking-1", "user-1", "Customer requested cancellation"))
                .thenReturn(booking);
        when(paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc("hotel-booking-1"))
                .thenReturn(Optional.of(payment));
        when(refundService.processRefund(eq("payment-rzp-1"), any(), eq("user-1")))
                .thenReturn(RefundResponse.builder().id("refund-rzp-1").status(RefundStatus.PROCESSING).build());

        var response = controller.cancelBooking(
                "hotel-booking-1",
                new HotelBookingDto.CancelHotelBookingRequest("Customer requested cancellation"),
                null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(refundService).processRefund(eq("payment-rzp-1"), any(), eq("user-1"));
        verify(refundService, never()).processDemoHotelRefund(anyString(), anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    @DisplayName("Missing Razorpay hotel refund is recovered using the saved booking payment")
    void ensureRefundRecoversMissingRazorpayHotelRefund() {
        HotelBookingDto.HotelBookingResponse booking = cancelledBooking(new BigDecimal("1250.00"));
        Payment payment = Payment.builder()
                .id("payment-rzp-1")
                .bookingId("hotel-booking-1")
                .bookingReference("HTL-123ABC")
                .userId("user-1")
                .paymentMethod(PaymentMethod.RAZORPAY)
                .paymentStatus(PaymentStatus.VERIFIED)
                .amount(new BigDecimal("2000.00"))
                .amountPaise(200000L)
                .build();
        RefundResponse refund = RefundResponse.builder()
                .id("refund-rzp-1")
                .refundNumber("RF-RZP123")
                .paymentId("payment-rzp-1")
                .bookingId("hotel-booking-1")
                .bookingReference("HTL-123ABC")
                .amount(new BigDecimal("1250.00"))
                .status(RefundStatus.PROCESSING)
                .build();

        when(hotelBookingService.getBookingById("hotel-booking-1", "user-1")).thenReturn(booking);
        when(refundService.getRefundByBookingId("hotel-booking-1", "user-1", false))
                .thenThrow(new ResourceNotFoundException("Refund", "bookingId", "hotel-booking-1"));
        when(paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc("hotel-booking-1"))
                .thenReturn(Optional.of(payment));
        when(refundService.processRefund(eq("payment-rzp-1"), any(), eq("user-1"))).thenReturn(refund);

        var response = controller.ensureRefundForBooking("hotel-booking-1", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(refundService).processRefund(eq("payment-rzp-1"), any(), eq("user-1"));
        verify(refundService, never()).processDemoHotelRefund(anyString(), anyString(), anyString(), anyString(), any(), anyString());
    }

    private static HotelBookingDto.HotelBookingResponse cancelledBooking(BigDecimal refundAmount) {
        Instant now = Instant.now();
        return new HotelBookingDto.HotelBookingResponse(
                "hotel-booking-1", "HTL-123ABC", "user-1", "user@example.com",
                "hotel-1", "Test Hotel", "Bengaluru", "Hotel Road", null,
                "room-1", "Deluxe Room", RoomCategory.DELUXE,
                LocalDate.now().plusDays(2), LocalDate.now().plusDays(4), 2, 1, 1,
                "Guest One", "user@example.com", "+910000000000", null,
                new BigDecimal("1000.00"), new BigDecimal("2000.00"), new BigDecimal("240.00"),
                BigDecimal.ZERO, new BigDecimal("2240.00"), "INR", BookingStatus.CANCELLED,
                "payment-1", null, "PAID", "Standard cancellation", now,
                "Customer requested cancellation", refundAmount, now, now, null);
    }
}
