package com.smarttravel.modules.payment.service;

import com.mongodb.client.result.UpdateResult;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.service.BookingStateMachine;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
import com.smarttravel.modules.notification.dto.NotificationSendRequest;
import com.smarttravel.modules.notification.model.NotificationChannel;
import com.smarttravel.modules.notification.model.NotificationType;
import com.smarttravel.modules.notification.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Optional;

/**
 * Shared atomic settlement and notification helper for hotel reservation payments.
 * Used by both direct payment verification and asynchronous Razorpay webhook reconciliation.
 */
final class HotelBookingPaymentSupport {

    private static final Logger log = LoggerFactory.getLogger(HotelBookingPaymentSupport.class);

    enum SettlementOutcome {
        CONFIRMED,
        ALREADY_CONFIRMED,
        LATE_CONFLICT
    }

    private HotelBookingPaymentSupport() {
    }

    static Optional<HotelBooking> findHotelBookingByIdOrRef(HotelBookingRepository repo, String bookingIdOrRef) {
        if (repo == null || bookingIdOrRef == null || bookingIdOrRef.isBlank()) {
            return Optional.empty();
        }
        return repo.findById(bookingIdOrRef)
                .or(() -> repo.findByBookingReference(bookingIdOrRef.toUpperCase()));
    }

    static SettlementOutcome confirmHotelBooking(HotelBooking hotelBooking,
                                                   String razorpayOrderId,
                                                   String razorpayPaymentId,
                                                   HotelBookingRepository hotelBookingRepository,
                                                   MongoTemplate mongoTemplate,
                                                   BookingStateMachine bookingStateMachine) {
        if (hotelBooking.getStatus() == BookingStatus.CONFIRMED) {
            boolean needsPaymentMetadata = !"PAID".equalsIgnoreCase(hotelBooking.getPaymentStatus())
                    || (razorpayPaymentId != null && !razorpayPaymentId.equals(hotelBooking.getPaymentId()));
            if (needsPaymentMetadata && hotelBookingRepository != null) {
                hotelBooking.setPaymentStatus("PAID");
                if (razorpayPaymentId != null && !razorpayPaymentId.isBlank()) {
                    hotelBooking.setPaymentId(razorpayPaymentId);
                }
                if (razorpayOrderId != null && !razorpayOrderId.isBlank()) {
                    hotelBooking.setRazorpayOrderId(razorpayOrderId);
                }
                hotelBooking.setUpdatedAt(Instant.now());
                hotelBookingRepository.save(hotelBooking);
            }
            return SettlementOutcome.ALREADY_CONFIRMED;
        }

        if (hotelBooking.getStatus() == BookingStatus.CANCELLED || hotelBooking.getStatus() == BookingStatus.EXPIRED) {
            return SettlementOutcome.LATE_CONFLICT;
        }

        bookingStateMachine.validateTransition(hotelBooking.getStatus(), BookingStatus.CONFIRMED);
        Instant now = Instant.now();

        if (mongoTemplate != null) {
            Query query = Query.query(
                    Criteria.where("_id").is(hotelBooking.getId())
                            .and("status").is(BookingStatus.PENDING)
            );
            Update update = new Update()
                    .set("status", BookingStatus.CONFIRMED)
                    .set("paymentStatus", "PAID")
                    .set("updatedAt", now);
            if (razorpayPaymentId != null && !razorpayPaymentId.isBlank()) {
                update.set("paymentId", razorpayPaymentId);
            }
            if (razorpayOrderId != null && !razorpayOrderId.isBlank()) {
                update.set("razorpayOrderId", razorpayOrderId);
            }

            UpdateResult result = mongoTemplate.updateFirst(query, update, HotelBooking.class);
            if (result.getModifiedCount() == 0) {
                HotelBooking current = hotelBookingRepository != null
                        ? hotelBookingRepository.findById(hotelBooking.getId()).orElse(null)
                        : null;
                if (current != null && (current.getStatus() == BookingStatus.CANCELLED || current.getStatus() == BookingStatus.EXPIRED)) {
                    return SettlementOutcome.LATE_CONFLICT;
                }
                if (current != null && current.getStatus() == BookingStatus.CONFIRMED) {
                    return SettlementOutcome.ALREADY_CONFIRMED;
                }
            }
        }

        hotelBooking.setStatus(BookingStatus.CONFIRMED);
        hotelBooking.setPaymentStatus("PAID");
        if (razorpayPaymentId != null && !razorpayPaymentId.isBlank()) {
            hotelBooking.setPaymentId(razorpayPaymentId);
        }
        if (razorpayOrderId != null && !razorpayOrderId.isBlank()) {
            hotelBooking.setRazorpayOrderId(razorpayOrderId);
        }
        hotelBooking.setUpdatedAt(now);

        if (mongoTemplate == null && hotelBookingRepository != null) {
            hotelBookingRepository.save(hotelBooking);
        }

        return SettlementOutcome.CONFIRMED;
    }

    static void notifyHotelConfirmed(HotelBooking hotelBooking,
                                     String razorpayPaymentId,
                                     NotificationService notificationService) {
        if (notificationService == null || hotelBooking == null || hotelBooking.getUserId() == null) {
            return;
        }
        try {
            String recipient = hotelBooking.getPrimaryGuestEmail() != null && !hotelBooking.getPrimaryGuestEmail().isBlank()
                    ? hotelBooking.getPrimaryGuestEmail()
                    : hotelBooking.getUserEmail();
            String subject = String.format("Hotel Reservation Confirmed: %s (%s)",
                    hotelBooking.getHotelName(), hotelBooking.getBookingReference());
            String content = String.format(
                    "Your stay at %s (%s, %s to %s) is confirmed. Reference: %s, Payment ID: %s, Amount Paid: %s %s.",
                    hotelBooking.getHotelName(),
                    hotelBooking.getRoomTypeName(),
                    hotelBooking.getCheckInDate(),
                    hotelBooking.getCheckOutDate(),
                    hotelBooking.getBookingReference(),
                    razorpayPaymentId != null ? razorpayPaymentId : "VERIFIED",
                    hotelBooking.getCurrency() != null ? hotelBooking.getCurrency() : "INR",
                    hotelBooking.getTotalAmount()
            );

            notificationService.sendNotification(NotificationSendRequest.builder()
                    .userId(hotelBooking.getUserId())
                    .bookingId(hotelBooking.getId())
                    .notificationType(NotificationType.HOTEL_BOOKING_CONFIRMED)
                    .channel(NotificationChannel.EMAIL)
                    .recipient(recipient)
                    .subject(subject)
                    .content(content)
                    .eventId("hotel_conf_" + hotelBooking.getId())
                    .build());
        } catch (Exception ex) {
            log.warn("Non-fatal: Failed to dispatch confirmation notification for hotel booking {}: {}",
                    hotelBooking.getId(), ex.getMessage());
        }
    }

    static void notifyHotelPaymentFailed(HotelBooking hotelBooking,
                                         String failureReason,
                                         String razorpayOrderId,
                                         NotificationService notificationService) {
        if (notificationService == null || hotelBooking == null || hotelBooking.getUserId() == null) {
            return;
        }
        try {
            String recipient = hotelBooking.getPrimaryGuestEmail() != null && !hotelBooking.getPrimaryGuestEmail().isBlank()
                    ? hotelBooking.getPrimaryGuestEmail()
                    : hotelBooking.getUserEmail();
            notificationService.sendNotification(NotificationSendRequest.builder()
                    .userId(hotelBooking.getUserId())
                    .bookingId(hotelBooking.getId())
                    .notificationType(NotificationType.HOTEL_PAYMENT_FAILED)
                    .channel(NotificationChannel.EMAIL)
                    .recipient(recipient)
                    .subject("Hotel Payment Failed: " + hotelBooking.getBookingReference())
                    .content(String.format("Payment attempt for %s (%s) failed: %s. You can retry payment before your hold expires.",
                            hotelBooking.getHotelName(), hotelBooking.getBookingReference(),
                            failureReason != null ? failureReason : "Gateway declined transaction"))
                    .eventId("hotel_fail_" + (razorpayOrderId != null ? razorpayOrderId : hotelBooking.getId()))
                    .build());
        } catch (Exception ex) {
            log.warn("Non-fatal: Failed to dispatch failure notification for hotel booking {}: {}",
                    hotelBooking.getId(), ex.getMessage());
        }
    }
}
