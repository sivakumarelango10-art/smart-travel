package com.smarttravel.modules.booking.controller;

import com.smarttravel.common.response.ApiResponse;
import com.smarttravel.modules.booking.dto.BoardingPassVerificationResponse;
import com.smarttravel.modules.booking.model.BoardingPass;
import com.smarttravel.modules.booking.model.Booking;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.repository.BoardingPassRepository;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.payment.model.PaymentStatus;
import com.smarttravel.modules.payment.repository.PaymentRepository;
import com.smarttravel.modules.ticket.model.Ticket;
import com.smarttravel.modules.ticket.model.TicketStatus;
import com.smarttravel.modules.ticket.repository.TicketRepository;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

/** Public SmartTravel record verification for scanned boarding-pass QR codes. */
@RestController
@RequestMapping({"/api/v1/boarding-passes", "/v1/boarding-passes"})
public class BoardingPassVerificationController {
    private final BoardingPassRepository boardingPassRepository;
    private final BookingRepository bookingRepository;
    private final TicketRepository ticketRepository;
    private final PaymentRepository paymentRepository;

    public BoardingPassVerificationController(BoardingPassRepository boardingPassRepository,
                                               BookingRepository bookingRepository,
                                               TicketRepository ticketRepository,
                                               PaymentRepository paymentRepository) {
        this.boardingPassRepository = boardingPassRepository;
        this.bookingRepository = bookingRepository;
        this.ticketRepository = ticketRepository;
        this.paymentRepository = paymentRepository;
    }

    @GetMapping("/verify")
    @Operation(summary = "Verify a SmartTravel boarding pass",
            description = "Checks the exact pass token against the stored pass, confirmed booking, issued ticket, and verified payment.")
    public ResponseEntity<ApiResponse<BoardingPassVerificationResponse>> verifyBoardingPass(
            @RequestParam("token") String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return ResponseEntity.badRequest().body(ApiResponse.<BoardingPassVerificationResponse>builder()
                    .success(false).message("Token is required for verification").build());
        }

        String token = rawToken.trim();
        // Legacy PDF417/STBP payloads are supported only by their exact pass number.
        if (token.startsWith("STBP|")) {
            String[] parts = token.split("\\|");
            token = parts.length > 1 ? parts[1] : "";
        }

        Optional<BoardingPass> pass = boardingPassRepository.findByVerificationToken(token);
        if (pass.isEmpty()) {
            // Only records created before opaque tokens were introduced may use the legacy pass number.
            Optional<BoardingPass> legacy = boardingPassRepository.findByBoardingPassNumber(token)
                    .filter(candidate -> candidate.getVerificationToken() == null
                            || candidate.getVerificationToken().isBlank());
            pass = legacy;
        }
        if (pass.isEmpty()) {
            return rejected("Unknown or retired boarding-pass token", "REJECTED");
        }

        BoardingPass bp = pass.get();
        Booking booking = bp.getBookingId() == null ? null
                : bookingRepository.findById(bp.getBookingId()).orElse(null);
        Ticket ticket = bp.getBookingId() == null ? null
                : ticketRepository.findFirstByBookingId(bp.getBookingId()).orElse(null);
        boolean paymentVerified = bp.getBookingId() != null
                && paymentRepository.findByBookingId(bp.getBookingId()).stream()
                .anyMatch(p -> p.getPaymentStatus() == PaymentStatus.VERIFIED);

        String invalidReason = null;
        String status = "REJECTED";
        if (booking == null) {
            invalidReason = "The linked booking could not be found.";
            status = "NOT_FOUND";
        } else if (booking.getStatus() != BookingStatus.CONFIRMED) {
            invalidReason = "The linked booking is not confirmed (" + booking.getStatus() + ").";
            status = booking.getStatus().name();
        } else if (ticket == null || ticket.getStatus() != TicketStatus.ISSUED) {
            invalidReason = "There is no currently issued e-ticket for this booking.";
            status = ticket == null ? "TICKET_NOT_FOUND" : ticket.getStatus().name();
        } else if (!paymentVerified) {
            invalidReason = "No verified payment record is linked to this booking.";
            status = "PAYMENT_NOT_VERIFIED";
        }

        if (invalidReason != null) {
            return ResponseEntity.ok(ApiResponse.success("Boarding pass validation result",
                    BoardingPassVerificationResponse.builder()
                            .valid(false).message(invalidReason)
                            .boardingPassNumber(bp.getBoardingPassNumber())
                            .bookingReference(bp.getBookingReference())
                            .flightNumber(bp.getFlightNumber()).status(status).build()));
        }

        BoardingPassVerificationResponse response = BoardingPassVerificationResponse.builder()
                .valid(true)
                .message("Boarding-pass record and payment are verified in SmartTravel. This is not an airline or airport security clearance.")
                .boardingPassNumber(bp.getBoardingPassNumber())
                .bookingReference(bp.getBookingReference())
                .passengerName(bp.getPassengerName())
                .flightNumber(bp.getFlightNumber())
                .airline(bp.getAirline())
                .seatNumber(bp.getSeatNumber())
                .cabinClass(bp.getCabinClass())
                .departureAirport(bp.getDepartureAirport())
                .arrivalAirport(bp.getArrivalAirport())
                .departureTime(bp.getDepartureTime())
                .boardingTime(bp.getBoardingTime())
                .gate(bp.getGate())
                .terminal(bp.getTerminal())
                .boardingGroup(bp.getBoardingGroup())
                .status("VERIFIED")
                .build();
        return ResponseEntity.ok(ApiResponse.success("Boarding pass verified in SmartTravel", response));
    }

    private ResponseEntity<ApiResponse<BoardingPassVerificationResponse>> rejected(String message, String status) {
        return ResponseEntity.ok(ApiResponse.success("Boarding pass validation result",
                BoardingPassVerificationResponse.builder().valid(false).message(message).status(status).build()));
    }
}
