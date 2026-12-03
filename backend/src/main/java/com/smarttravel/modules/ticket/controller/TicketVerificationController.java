package com.smarttravel.modules.ticket.controller;

import com.smarttravel.common.response.ApiResponse;
import com.smarttravel.modules.booking.model.Booking;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.payment.model.PaymentStatus;
import com.smarttravel.modules.payment.repository.PaymentRepository;
import com.smarttravel.modules.ticket.model.Ticket;
import com.smarttravel.modules.ticket.model.TicketStatus;
import com.smarttravel.modules.ticket.repository.TicketRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public, read-only ticket status lookup for QR scans. */
@RestController
@RequestMapping({"/api/v1/tickets/verify", "/v1/tickets/verify"})
public class TicketVerificationController {
    private final TicketRepository ticketRepository;
    private final BookingRepository bookingRepository;
    private final PaymentRepository paymentRepository;

    public TicketVerificationController(TicketRepository ticketRepository,
                                        BookingRepository bookingRepository,
                                        PaymentRepository paymentRepository) {
        this.ticketRepository = ticketRepository;
        this.bookingRepository = bookingRepository;
        this.paymentRepository = paymentRepository;
    }

    @GetMapping("/{token}")
    public ResponseEntity<ApiResponse<TicketVerification>> verify(@PathVariable String token) {
        Ticket ticket = ticketRepository.findByVerificationToken(token).orElseGet(() ->
                ticketRepository.findByTicketNumber(token)
                        .filter(legacy -> legacy.getVerificationToken() == null
                                || legacy.getVerificationToken().isBlank())
                        .orElse(null));
        if (ticket == null) {
            return ResponseEntity.ok(ApiResponse.success("Ticket verification result",
                    new TicketVerification(false, "No matching ticket was found.", null, null,
                            null, null, null, null, null, null, null)));
        }

        Booking booking = bookingRepository.findById(ticket.getBookingId()).orElse(null);
        boolean paid = paymentRepository.findByBookingId(ticket.getBookingId()).stream()
                .anyMatch(payment -> payment.getPaymentStatus() == PaymentStatus.VERIFIED);
        boolean valid = booking != null
                && booking.getStatus() == BookingStatus.CONFIRMED
                && ticket.getStatus() == TicketStatus.ISSUED
                && paid;
        String message = valid
                ? "Ticket, booking, and payment are verified in SmartTravel."
                : "Ticket is not currently valid. Check booking, ticket, and payment status.";
        return ResponseEntity.ok(ApiResponse.success("Ticket verification result",
                new TicketVerification(valid, message, ticket.getTicketNumber(), ticket.getBookingReference(),
                        ticket.getFlightNumber(), ticket.getAirline(),
                        ticket.getDepartureAirport() != null ? ticket.getDepartureAirport().getCode() : null,
                        ticket.getArrivalAirport() != null ? ticket.getArrivalAirport().getCode() : null,
                        ticket.getDepartureTime(), ticket.getArrivalTime(),
                        ticket.getStatus() != null ? ticket.getStatus().name() : "UNKNOWN")));
    }

    public record TicketVerification(boolean valid, String message, String ticketNumber,
                                     String bookingReference, String flightNumber, String airline,
                                     String departureAirport, String arrivalAirport,
                                     java.time.Instant departureTime, java.time.Instant arrivalTime,
                                     String ticketStatus) {}
}
