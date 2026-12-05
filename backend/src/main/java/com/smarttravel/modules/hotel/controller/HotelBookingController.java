package com.smarttravel.modules.hotel.controller;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import com.smarttravel.common.response.ApiResponse;
import com.smarttravel.common.security.SecurityUtils;
import com.smarttravel.common.security.UserPrincipal;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.hotel.dto.HotelBookingDto;
import com.smarttravel.modules.hotel.service.HotelBookingService;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.model.PaymentMethod;
import com.smarttravel.modules.payment.model.PaymentStatus;
import com.smarttravel.modules.payment.repository.PaymentRepository;
import com.smarttravel.modules.payment.refund.dto.RefundProcessRequest;
import com.smarttravel.modules.payment.refund.dto.RefundResponse;
import com.smarttravel.modules.payment.refund.model.RefundReason;
import com.smarttravel.modules.payment.refund.service.RefundService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/api/v1/hotels", "/v1/hotels", "/api/hotels"})
@Tag(name = "Hotel Bookings", description = "Hotel Room Reservations, Pricing, and Booking Management APIs")
public class HotelBookingController {

    private static final Logger log = LoggerFactory.getLogger(HotelBookingController.class);

    private final HotelBookingService hotelBookingService;
    private final RefundService refundService;
    private final PaymentRepository paymentRepository;

    @org.springframework.beans.factory.annotation.Autowired
    public HotelBookingController(HotelBookingService hotelBookingService,
                                  RefundService refundService,
                                  PaymentRepository paymentRepository) {
        this.hotelBookingService = hotelBookingService;
        this.refundService = refundService;
        this.paymentRepository = paymentRepository;
    }

    // Retained for lightweight controller unit tests that do not exercise refund handling.
    public HotelBookingController(HotelBookingService hotelBookingService) {
        this(hotelBookingService, null, null);
    }

    @Operation(summary = "Calculate authoritative stay price and tax breakdown (Public)")
    @PostMapping("/pricing/calculate")
    public ResponseEntity<ApiResponse<HotelBookingDto.PriceCalculateResponse>> calculatePrice(
            @Valid @RequestBody HotelBookingDto.PriceCalculateRequest request) {
        HotelBookingDto.PriceCalculateResponse response = hotelBookingService.calculatePrice(request);
        return ResponseEntity.ok(ApiResponse.success("Price calculated successfully", response));
    }

    @Operation(summary = "Create a Hotel Room Reservation (Requires Authentication)")
    @PostMapping("/bookings")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<HotelBookingDto.HotelBookingResponse>> createBooking(
            @Valid @RequestBody HotelBookingDto.CreateHotelBookingRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        String userId = principal != null ? principal.getId() : SecurityUtils.getRequiredCurrentUserId();
        String userEmail = principal != null ? principal.getEmail() : SecurityUtils.getRequiredCurrentUserEmail();

        HotelBookingDto.HotelBookingResponse response = hotelBookingService.createBooking(request, userId, userEmail);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Hotel reservation hold created; payment is required to confirm it", response));
    }

    @Operation(summary = "Get Authenticated User's Hotel Bookings")
    @GetMapping("/bookings/my")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Page<HotelBookingDto.HotelBookingResponse>>> getMyBookings(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @AuthenticationPrincipal UserPrincipal principal) {
        String userId = principal != null ? principal.getId() : SecurityUtils.getRequiredCurrentUserId();
        Pageable pageable = PageRequest.of(page, Math.min(size, 50));
        Page<HotelBookingDto.HotelBookingResponse> bookings = hotelBookingService.getUserBookings(userId, pageable);
        return ResponseEntity.ok(ApiResponse.success("Hotel bookings retrieved successfully", bookings));
    }

    @Operation(summary = "Get Hotel Booking Details by ID")
    @GetMapping("/bookings/{id}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<HotelBookingDto.HotelBookingResponse>> getBookingById(
            @PathVariable String id,
            @AuthenticationPrincipal UserPrincipal principal) {
        String userId = principal != null ? principal.getId() : SecurityUtils.getRequiredCurrentUserId();
        HotelBookingDto.HotelBookingResponse booking = hotelBookingService.getBookingById(id, userId);
        return ResponseEntity.ok(ApiResponse.success("Hotel booking retrieved successfully", booking));
    }

    @Operation(summary = "Get Hotel Booking Details by PNR Reference")
    @GetMapping("/bookings/reference/{reference}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<HotelBookingDto.HotelBookingResponse>> getBookingByReference(
            @PathVariable String reference,
            @AuthenticationPrincipal UserPrincipal principal) {
        String userId = principal != null ? principal.getId() : SecurityUtils.getRequiredCurrentUserId();
        HotelBookingDto.HotelBookingResponse booking = hotelBookingService.getBookingByReference(reference, userId);
        return ResponseEntity.ok(ApiResponse.success("Hotel booking retrieved successfully", booking));
    }

    @Operation(summary = "Cancel Hotel Reservation with Automated Refund Calculation")
    @PostMapping("/bookings/{id}/cancel")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<HotelBookingDto.HotelBookingResponse>> cancelBooking(
            @PathVariable String id,
            @RequestBody(required = false) HotelBookingDto.CancelHotelBookingRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        String userId = principal != null ? principal.getId() : SecurityUtils.getRequiredCurrentUserId();
        String reason = request != null ? request.cancellationReason() : "Traveler requested cancellation";
        HotelBookingDto.HotelBookingResponse cancelled = hotelBookingService.cancelBooking(id, userId, reason);

        // Persist a refund record for verified payments without failing an already-saved
        // cancellation if refund creation fails; recovery remains available on details.
        if (refundService != null && paymentRepository != null
                && cancelled.refundAmount() != null
                && cancelled.refundAmount().compareTo(java.math.BigDecimal.ZERO) > 0) {
            try {
                Payment payment = paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc(cancelled.id())
                        .filter(p -> p.getPaymentStatus() == PaymentStatus.VERIFIED)
                        .orElse(null);
                if (payment != null) {
                    if (payment.getPaymentMethod() == PaymentMethod.DEMO) {
                        refundService.processDemoHotelRefund(
                                payment.getId(),
                                cancelled.id(),
                                cancelled.bookingReference(),
                                userId,
                                cancelled.refundAmount(),
                                reason
                        );
                    } else if (payment.getPaymentMethod() == PaymentMethod.RAZORPAY) {
                        refundService.processRefund(
                                payment.getId(),
                                new RefundProcessRequest(RefundReason.CUSTOMER_CANCELLATION, reason),
                                userId
                        );
                    }
                }
            } catch (Exception ex) {
                // Cancellation has already been saved. Do not report the cancellation as
                // failed just because refund persistence failed; the details endpoint can
                // safely retry creation using the amount saved on the cancelled booking.
                log.error("Hotel booking {} was cancelled, but refund creation failed. "
                        + "Refund recovery is available from the booking details screen.",
                        cancelled.bookingReference(), ex);
            }
        }

        return ResponseEntity.ok(ApiResponse.success("Hotel reservation cancelled successfully", cancelled));
    }

    @Operation(summary = "Ensure Refund Details Exist for a Cancelled Hotel Booking")
    @PostMapping("/bookings/{id}/refund")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<RefundResponse>> ensureRefundForBooking(
            @PathVariable String id,
            @AuthenticationPrincipal UserPrincipal principal) {
        String userId = principal != null ? principal.getId() : SecurityUtils.getRequiredCurrentUserId();
        if (refundService == null || paymentRepository == null) {
            throw new IllegalStateException("Refund service is not available");
        }

        // This owner-scoped lookup is the authorization boundary for the request.
        HotelBookingDto.HotelBookingResponse booking = hotelBookingService.getBookingById(id, userId);
        if (booking.status() != BookingStatus.CANCELLED) {
            throw new BadRequestException("Refund details are available only for cancelled hotel bookings");
        }

        // Prefer the persisted record and make this operation idempotent.
        try {
            RefundResponse existing = refundService.getRefundByBookingId(id, userId, false);
            return ResponseEntity.ok(ApiResponse.success("Hotel refund details retrieved successfully", existing));
        } catch (ResourceNotFoundException missingRecord) {
            // Continue only when no booking-scoped refund exists.
        }

        java.math.BigDecimal refundAmount = booking.refundAmount();
        if (refundAmount == null || refundAmount.compareTo(java.math.BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("No monetary refund was recorded for this cancelled hotel booking");
        }

        Payment payment = paymentRepository.findFirstByBookingIdOrderByCreatedAtDesc(id)
                .orElseThrow(() -> new BadRequestException("No payment record exists for this cancelled hotel booking"));
        if (!java.util.Objects.equals(payment.getUserId(), userId)
                || !java.util.Objects.equals(payment.getBookingReference(), booking.bookingReference())) {
            throw new ResourceNotFoundException("Payment", "bookingId", id);
        }
        if (payment.getPaymentStatus() != PaymentStatus.VERIFIED) {
            throw new BadRequestException("The hotel payment is not verified; a refund cannot be initiated");
        }

        if (payment.getPaymentMethod() == PaymentMethod.DEMO) {
            // Reuse the server-calculated amount saved at cancellation. Never recalculate
            // against today's date because that could change the customer's refund tier.
            RefundResponse recovered = refundService.processDemoHotelRefund(
                    payment.getId(),
                    booking.id(),
                    booking.bookingReference(),
                    userId,
                    refundAmount,
                    booking.cancellationReason()
            );
            return ResponseEntity.ok(ApiResponse.success("Hotel refund details retrieved or recovered successfully", recovered));
        }

        if (payment.getPaymentMethod() == PaymentMethod.RAZORPAY) {
            RefundResponse recovered = refundService.processRefund(
                    payment.getId(),
                    new RefundProcessRequest(RefundReason.CUSTOMER_CANCELLATION, booking.cancellationReason()),
                    userId
            );
            return ResponseEntity.ok(ApiResponse.success("Hotel refund details retrieved or recovered successfully", recovered));
        }

        throw new BadRequestException("Automatic refund recovery is not supported for payment method: " + payment.getPaymentMethod());
    }

    @Operation(summary = "Get Refund Details for a Hotel Booking")
    @GetMapping("/bookings/{id}/refund")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<RefundResponse>> getRefundForBooking(
            @PathVariable String id,
            @AuthenticationPrincipal UserPrincipal principal) {
        String userId = principal != null ? principal.getId() : SecurityUtils.getRequiredCurrentUserId();
        if (refundService == null) {
            throw new IllegalStateException("Refund service is not available");
        }
        RefundResponse refund = refundService.getRefundByBookingId(id, userId, false);
        return ResponseEntity.ok(ApiResponse.success("Hotel refund details retrieved successfully", refund));
    }

    @Operation(summary = "Preview Refund Amount for a Hotel Booking")
    @GetMapping("/bookings/{id}/refund-preview")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<HotelBookingDto.HotelRefundCalculation>> getRefundPreview(
            @PathVariable String id,
            @AuthenticationPrincipal UserPrincipal principal) {
        String userId = principal != null ? principal.getId() : SecurityUtils.getRequiredCurrentUserId();
        HotelBookingDto.HotelRefundCalculation preview = hotelBookingService.calculateRefund(id, userId);
        return ResponseEntity.ok(ApiResponse.success("Refund preview calculated", preview));
    }
}
