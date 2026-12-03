package com.smarttravel.modules.hotel.controller;

import com.smarttravel.common.response.ApiResponse;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public, read-only verification endpoint for hotel voucher QR codes. */
@RestController
@RequestMapping({"/api/v1/hotels/bookings/verify", "/v1/hotels/bookings/verify"})
public class HotelBookingVerificationController {
    private final HotelBookingRepository repository;

    public HotelBookingVerificationController(HotelBookingRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/{token}")
    public ResponseEntity<ApiResponse<HotelVerification>> verifyByToken(@PathVariable String token) {
        HotelBooking booking = repository.findByVerificationToken(token).orElse(null);
        return ResponseEntity.ok(ApiResponse.success("Hotel reservation verification result", map(booking)));
    }

    /** Limited compatibility lookup for vouchers printed before opaque QR tokens were introduced. */
    @GetMapping("/by-reference/{reference}")
    public ResponseEntity<ApiResponse<HotelVerification>> verifyLegacyReference(@PathVariable String reference) {
        HotelBooking booking = repository.findByBookingReference(reference.toUpperCase())
                .filter(legacy -> legacy.getVerificationToken() == null
                        || legacy.getVerificationToken().isBlank())
                .orElse(null);
        return ResponseEntity.ok(ApiResponse.success("Hotel reservation verification result", map(booking)));
    }

    private HotelVerification map(HotelBooking booking) {
        if (booking == null) {
            return new HotelVerification(false, "No matching reservation was found.", null, null, null,
                    null, null, null, null, null, null);
        }
        boolean paid = "PAID".equalsIgnoreCase(booking.getPaymentStatus())
                || "VERIFIED".equalsIgnoreCase(booking.getPaymentStatus())
                || "COMPLETED".equalsIgnoreCase(booking.getPaymentStatus());
        boolean confirmed = booking.getStatus() == BookingStatus.CONFIRMED && paid;
        String message = confirmed
                ? "Reservation and payment are verified in SmartTravel."
                : "Reservation is not confirmed and paid. Current status: " + booking.getStatus()
                    + " / " + booking.getPaymentStatus() + ".";
        return new HotelVerification(confirmed, message, booking.getBookingReference(), booking.getHotelName(),
                booking.getHotelCity(), booking.getRoomTypeName(), booking.getCheckInDate(),
                booking.getCheckOutDate(), booking.getGuestCount(), booking.getRoomCount(),
                booking.getStatus() != null ? booking.getStatus().name() : "UNKNOWN");
    }

    public record HotelVerification(boolean valid, String message, String bookingReference,
                                    String hotelName, String hotelCity, String roomTypeName,
                                    java.time.LocalDate checkInDate, java.time.LocalDate checkOutDate,
                                    Integer guestCount, Integer roomCount, String status) {}
}
