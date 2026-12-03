package com.smarttravel.modules.booking.service;

import com.mongodb.client.result.UpdateResult;
import com.smarttravel.modules.booking.model.Booking;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
import com.smarttravel.modules.hotel.service.HotelService;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.model.PaymentStatus;
import com.smarttravel.modules.payment.repository.PaymentRepository;
import com.smarttravel.modules.payment.service.PaymentStateMachine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * Implementation of BookingExpirationService with atomic conditional state transitions,
 * compensating seat releases, and individual failure isolation.
 */
@Service
public class BookingExpirationServiceImpl implements BookingExpirationService {

    private static final Logger log = LoggerFactory.getLogger(BookingExpirationServiceImpl.class);

    private final BookingRepository bookingRepository;
    private final FlightInventoryReservationService reservationService;
    private final PaymentRepository paymentRepository;
    private final PaymentStateMachine paymentStateMachine;
    private final MongoTemplate mongoTemplate;
    private final com.smarttravel.modules.flight.service.SeatMapService seatMapService;
    private final HotelBookingRepository hotelBookingRepository;
    private final HotelService hotelService;

    @org.springframework.beans.factory.annotation.Autowired
    public BookingExpirationServiceImpl(BookingRepository bookingRepository,
                                        FlightInventoryReservationService reservationService,
                                        PaymentRepository paymentRepository,
                                        PaymentStateMachine paymentStateMachine,
                                        MongoTemplate mongoTemplate,
                                        @org.springframework.beans.factory.annotation.Autowired(required = false) @org.springframework.context.annotation.Lazy com.smarttravel.modules.flight.service.SeatMapService seatMapService,
                                        @org.springframework.beans.factory.annotation.Autowired(required = false) HotelBookingRepository hotelBookingRepository,
                                        @org.springframework.beans.factory.annotation.Autowired(required = false) @org.springframework.context.annotation.Lazy HotelService hotelService) {
        this.bookingRepository = bookingRepository;
        this.reservationService = reservationService;
        this.paymentRepository = paymentRepository;
        this.paymentStateMachine = paymentStateMachine;
        this.mongoTemplate = mongoTemplate;
        this.seatMapService = seatMapService;
        this.hotelBookingRepository = hotelBookingRepository;
        this.hotelService = hotelService;
    }

    public BookingExpirationServiceImpl(BookingRepository bookingRepository,
                                        FlightInventoryReservationService reservationService,
                                        PaymentRepository paymentRepository,
                                        PaymentStateMachine paymentStateMachine,
                                        MongoTemplate mongoTemplate,
                                        com.smarttravel.modules.flight.service.SeatMapService seatMapService) {
        this(bookingRepository, reservationService, paymentRepository, paymentStateMachine, mongoTemplate, seatMapService, null, null);
    }

    public BookingExpirationServiceImpl(BookingRepository bookingRepository,
                                        FlightInventoryReservationService reservationService,
                                        PaymentRepository paymentRepository,
                                        PaymentStateMachine paymentStateMachine,
                                        MongoTemplate mongoTemplate) {
        this(bookingRepository, reservationService, paymentRepository, paymentStateMachine, mongoTemplate, null, null, null);
    }

    @Override
    public int expireOverdueBookings() {
        Instant now = Instant.now();
        int expiredCount = 0;

        List<Booking> overdueBookings = bookingRepository.findByStatusAndExpiresAtBefore(BookingStatus.PENDING, now);
        if (!overdueBookings.isEmpty()) {
            log.info("Found {} overdue PENDING flight bookings eligible for expiration", overdueBookings.size());
            for (Booking booking : overdueBookings) {
                try {
                    if (expireSingleBooking(booking)) {
                        expiredCount++;
                    }
                } catch (Exception ex) {
                    log.error("Failed to process expiration for booking ID: {}. Continuing.", booking.getId(), ex);
                }
            }
        }

        if (hotelBookingRepository != null) {
            List<HotelBooking> overdueHotelBookings =
                    hotelBookingRepository.findByStatusAndExpiresAtBefore(BookingStatus.PENDING, now);
            if (!overdueHotelBookings.isEmpty()) {
                log.info("Found {} overdue PENDING hotel bookings eligible for expiration", overdueHotelBookings.size());
                for (HotelBooking hb : overdueHotelBookings) {
                    try {
                        if (expireSingleHotelBooking(hb)) {
                            expiredCount++;
                        }
                    } catch (Exception ex) {
                        log.error("Failed to process expiration for hotel booking ID: {}. Continuing.", hb.getId(), ex);
                    }
                }
            }
        }

        if (expiredCount > 0) {
            log.info("Successfully expired {} overdue bookings (flights & hotels)", expiredCount);
        }
        return expiredCount;
    }

    @Override
    public boolean expireBooking(String bookingId) {
        if (bookingId == null || bookingId.isBlank()) {
            return false;
        }
        Booking booking = bookingRepository.findById(bookingId).orElse(null);
        if (booking != null) {
            return expireSingleBooking(booking);
        }
        if (hotelBookingRepository != null) {
            HotelBooking hb = hotelBookingRepository.findById(bookingId).orElse(null);
            if (hb != null) {
                return expireSingleHotelBooking(hb);
            }
        }
        return false;
    }

    private boolean expireSingleBooking(Booking booking) {
        // 1. Atomic conditional transition PENDING -> EXPIRED
        Query query = Query.query(
                Criteria.where("_id").is(booking.getId())
                        .and("status").is(BookingStatus.PENDING)
        );

        Update update = new Update()
                .set("status", BookingStatus.EXPIRED)
                .set("updatedAt", Instant.now());

        UpdateResult result = mongoTemplate.updateFirst(query, update, Booking.class);

        if (result.getModifiedCount() == 0) {
            // Concurrent confirmation or cancellation won the race
            log.info("Booking ID: {} is no longer in PENDING state (concurrently updated). Skipping seat release.", booking.getId());
            return false;
        }

        // 2. Atomically release reserved cabin seats back to inventory
        boolean seatsReleased = reservationService.releaseSeats(
                booking.getFlightId(),
                booking.getCabinClass(),
                booking.getPassengerCount()
        );

        if (seatsReleased) {
            log.info("Booking ID: {} (PNR: {}) EXPIRED. Released {} seats in cabin {} for flight ID: {}",
                    booking.getId(), booking.getBookingReference(), booking.getPassengerCount(), booking.getCabinClass(), booking.getFlightId());
        } else {
            log.error("Failed to release seats for expired booking ID: {}, flight ID: {}, cabin: {}",
                    booking.getId(), booking.getFlightId(), booking.getCabinClass());
        }

        // Release physical seats
        if (seatMapService != null) {
            try {
                seatMapService.releaseSeats(booking.getId());
            } catch (Exception ex) {
                log.warn("Non-fatal: Error releasing physical seats for expired booking ID: {}", booking.getId(), ex);
            }
        }

        // 3. Mark active payments for this booking as EXPIRED
        expirePaymentsForBooking(booking.getId());

        return true;
    }

    private boolean expireSingleHotelBooking(HotelBooking hotelBooking) {
        if (mongoTemplate != null) {
            Query query = Query.query(
                    Criteria.where("_id").is(hotelBooking.getId())
                            .and("status").is(BookingStatus.PENDING)
            );
            Update update = new Update()
                    .set("status", BookingStatus.EXPIRED)
                    .set("paymentStatus", "EXPIRED")
                    .set("updatedAt", Instant.now());

            UpdateResult result = mongoTemplate.updateFirst(query, update, HotelBooking.class);
            if (result.getModifiedCount() == 0) {
                log.info("HotelBooking ID: {} is no longer PENDING (concurrently updated). Skipping room release.", hotelBooking.getId());
                return false;
            }
        } else if (hotelBooking.getStatus() != BookingStatus.PENDING) {
            return false;
        } else {
            hotelBooking.setStatus(BookingStatus.EXPIRED);
            hotelBooking.setPaymentStatus("EXPIRED");
            hotelBooking.setUpdatedAt(Instant.now());
            hotelBookingRepository.save(hotelBooking);
        }

        if (hotelService != null) {
            try {
                hotelService.releaseRoom(hotelBooking.getHotelId(), hotelBooking.getRoomTypeId(), hotelBooking.getRoomCount());
                log.info("HotelBooking ID: {} (ref: {}) EXPIRED. Released {} room(s) for hotel ID: {}",
                        hotelBooking.getId(), hotelBooking.getBookingReference(), hotelBooking.getRoomCount(), hotelBooking.getHotelId());
            } catch (Exception ex) {
                log.error("Failed to release room inventory for expired hotel booking ID: {}", hotelBooking.getId(), ex);
            }
        }

        expirePaymentsForBooking(hotelBooking.getId());
        return true;
    }

    private void expirePaymentsForBooking(String bookingId) {
        try {
            List<Payment> payments = paymentRepository.findByBookingId(bookingId);
            for (Payment p : payments) {
                if (paymentStateMachine.isValidTransition(p.getPaymentStatus(), PaymentStatus.EXPIRED)) {
                    p.setPaymentStatus(PaymentStatus.EXPIRED);
                    p.setFailureReason("Booking expired due to payment timeout");
                    p.setUpdatedAt(Instant.now());
                    paymentRepository.save(p);
                }
            }
        } catch (Exception ex) {
            log.warn("Non-fatal: Error updating payment status to EXPIRED for booking ID: {}", bookingId, ex);
        }
    }
}
