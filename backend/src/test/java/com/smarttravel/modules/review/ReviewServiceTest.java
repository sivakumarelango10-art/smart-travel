package com.smarttravel.modules.review;

import com.smarttravel.common.exception.ConflictException;
import com.smarttravel.modules.booking.model.Booking;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.booking.repository.BookingRepository;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
import com.smarttravel.modules.review.dto.ReviewStatsDto;
import com.smarttravel.modules.review.model.Review;
import com.smarttravel.modules.review.model.ReviewStatus;
import com.smarttravel.modules.review.model.ReviewTargetType;
import com.smarttravel.modules.review.repository.ReviewRepository;
import com.smarttravel.modules.review.service.ReviewMediaStorageService;
import com.smarttravel.modules.review.service.ReviewServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReviewServiceTest {

    @Mock
    private ReviewRepository reviewRepository;

    @Mock
    private ReviewMediaStorageService mediaStorageService;

    @Mock
    private MongoTemplate mongoTemplate;

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private HotelBookingRepository hotelBookingRepository;

    @InjectMocks
    private ReviewServiceImpl reviewService;

    @Test
    @DisplayName("createReview persists new verified review when valid")
    void testCreateReview_Success() {
        HotelBooking ownedHotelBooking = HotelBooking.builder()
                .id("booking-123")
                .userId("user-1")
                .hotelId("hotel-01")
                .status(BookingStatus.CONFIRMED)
                .build();
        when(hotelBookingRepository.findById("booking-123")).thenReturn(Optional.of(ownedHotelBooking));
        when(reviewRepository.findByUserIdAndTargetId("user-1", "hotel-01")).thenReturn(Optional.empty());
        when(reviewRepository.save(any(Review.class))).thenAnswer(inv -> {
            Review r = inv.getArgument(0);
            r.setId("rev-01");
            return r;
        });

        Review result = reviewService.createReview(
                "user-1", "Aarav Sharma", ReviewTargetType.HOTEL,
                "hotel-01", "The Grand Palace", 4.5,
                5.0, 4.0, 4.5,
                "Stunning palace stay", "Everything was top-notch from breakfast to checkout.",
                "booking-123"
        );

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo("rev-01");
        assertThat(result.getRating()).isEqualTo(4.5);
        assertThat(result.isVerifiedPurchase()).isTrue();
        assertThat(result.getStatus()).isEqualTo(ReviewStatus.PUBLISHED);
    }

    @Test
    @DisplayName("createReview throws ConflictException if user already reviewed target")
    void testCreateReview_Duplicate() {
        Review existing = Review.builder().id("rev-old").userId("user-1").targetId("hotel-01").build();
        when(reviewRepository.findByUserIdAndTargetId("user-1", "hotel-01")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> reviewService.createReview(
                "user-1", "Aarav Sharma", ReviewTargetType.HOTEL,
                "hotel-01", "The Grand Palace", 5.0,
                5.0, 5.0, 5.0,
                "Title", "Body body body body body",
                null
        )).isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("voteHelpful toggles vote on/off and updates voter list")
    void testVoteHelpful_Toggle() {
        Review review = Review.builder()
                .id("rev-01")
                .userId("other-user")
                .helpfulVoters(new ArrayList<>())
                .build();

        when(reviewRepository.findById("rev-01")).thenReturn(Optional.of(review));
        when(reviewRepository.save(any(Review.class))).thenReturn(review);

        // First vote: adds user
        Review afterVote1 = reviewService.voteHelpful("rev-01", "user-1");
        assertThat(afterVote1.getHelpfulVoters()).contains("user-1");
        assertThat(afterVote1.getHelpfulCount()).isEqualTo(1);

        // Second vote: removes user (toggle)
        Review afterVote2 = reviewService.voteHelpful("rev-01", "user-1");
        assertThat(afterVote2.getHelpfulVoters()).doesNotContain("user-1");
        assertThat(afterVote2.getHelpfulCount()).isEqualTo(0);
    }

    @Test
    @DisplayName("flagReview auto-promotes status to FLAGGED when reaching 3 flags threshold")
    void testFlagReview_AutoFlagThreshold() {
        List<String> flags = new ArrayList<>(List.of("user-A", "user-B"));
        Review review = Review.builder()
                .id("rev-01")
                .userId("author-user")
                .status(ReviewStatus.PUBLISHED)
                .flaggedBy(flags)
                .build();

        when(reviewRepository.findById("rev-01")).thenReturn(Optional.of(review));
        when(reviewRepository.save(any(Review.class))).thenReturn(review);

        // 3rd flag from user-C
        Review result = reviewService.flagReview("rev-01", "user-C");

        assertThat(result.getFlaggedBy()).hasSize(3);
        assertThat(result.getStatus()).isEqualTo(ReviewStatus.FLAGGED);
    }

    @Test
    @DisplayName("Admin moderation: approveReview restores to PUBLISHED and clears flags")
    void testApproveReview() {
        List<String> flags = new ArrayList<>(List.of("user-A", "user-B", "user-C"));
        Review review = Review.builder()
                .id("rev-01")
                .userId("author-user")
                .status(ReviewStatus.FLAGGED)
                .flaggedBy(flags)
                .build();

        when(reviewRepository.findById("rev-01")).thenReturn(Optional.of(review));
        when(reviewRepository.save(any(Review.class))).thenReturn(review);

        Review approved = reviewService.approveReview("rev-01", "admin-1");
        assertThat(approved.getStatus()).isEqualTo(ReviewStatus.PUBLISHED);
        assertThat(approved.getFlaggedBy()).isEmpty();
        assertThat(approved.getModeratedBy()).isEqualTo("admin-1");
    }

    @Test
    @DisplayName("Admin moderation: hideReview sets status to HIDDEN")
    void testHideReview() {
        Review review = Review.builder()
                .id("rev-02")
                .userId("author-user")
                .status(ReviewStatus.PUBLISHED)
                .build();

        when(reviewRepository.findById("rev-02")).thenReturn(Optional.of(review));
        when(reviewRepository.save(any(Review.class))).thenReturn(review);

        Review hidden = reviewService.hideReview("rev-02", "admin-1");
        assertThat(hidden.getStatus()).isEqualTo(ReviewStatus.HIDDEN);
        assertThat(hidden.getModeratedBy()).isEqualTo("admin-1");
    }

    @Test
    @DisplayName("Admin moderation: removeReview sets status to REMOVED with custom reason")
    void testRemoveReview() {
        Review review = Review.builder()
                .id("rev-03")
                .userId("author-user")
                .status(ReviewStatus.FLAGGED)
                .build();

        when(reviewRepository.findById("rev-03")).thenReturn(Optional.of(review));
        when(reviewRepository.save(any(Review.class))).thenReturn(review);

        Review removed = reviewService.removeReview("rev-03", "admin-1", "Inappropriate offensive language");
        assertThat(removed.getStatus()).isEqualTo(ReviewStatus.REMOVED);
        assertThat(removed.getModerationNote()).isEqualTo("Inappropriate offensive language");
    }

    @Test
    @DisplayName("getReviewStats calculates distribution, averages, and counts correctly")
    void testGetReviewStats() {
        List<Review> mockReviews = List.of(
                Review.builder().rating(5.0).cleanlinessRating(5.0).serviceRating(4.0).valueRating(5.0).build(),
                Review.builder().rating(4.0).cleanlinessRating(4.0).serviceRating(4.0).valueRating(4.0).build(),
                Review.builder().rating(5.0).cleanlinessRating(5.0).serviceRating(5.0).valueRating(5.0).build()
        );

        when(reviewRepository.findPublishedByTarget("HOTEL", "hotel-01")).thenReturn(mockReviews);

        ReviewStatsDto stats = reviewService.getReviewStats(ReviewTargetType.HOTEL, "hotel-01");
        assertThat(stats.totalReviews()).isEqualTo(3);
        assertThat(stats.averageRating()).isEqualTo(4.7);
        assertThat(stats.count5Stars()).isEqualTo(2);
        assertThat(stats.count4Stars()).isEqualTo(1);
    }

    @Test
    @DisplayName("createReview strips verifiedPurchase when bookingId belongs to another user")
    void testCreateReview_SpoofedBookingIdNotVerified() {
        HotelBooking otherUserBooking = HotelBooking.builder()
                .id("booking-other")
                .userId("user-other")
                .hotelId("hotel-01")
                .status(BookingStatus.CONFIRMED)
                .build();
        when(reviewRepository.findByUserIdAndTargetId("user-1", "hotel-01")).thenReturn(Optional.empty());
        when(hotelBookingRepository.findById("booking-other")).thenReturn(Optional.of(otherUserBooking));
        when(reviewRepository.save(any(Review.class))).thenAnswer(inv -> inv.getArgument(0));

        Review result = reviewService.createReview(
                "user-1", "Aarav Sharma", ReviewTargetType.HOTEL,
                "hotel-01", "The Grand Palace", 5.0,
                5.0, 5.0, 5.0,
                "Spoof test", "Detailed review content for testing purchase badge verification.",
                "booking-other"
        );

        assertThat(result.isVerifiedPurchase()).isFalse();
        assertThat(result.getBookingId()).isNull();
    }

    @Test
    @DisplayName("createReview strips verifiedPurchase when flight booking is CANCELLED")
    void testCreateReview_CancelledFlightBookingNotVerified() {
        Booking cancelledBooking = new Booking();
        cancelledBooking.setId("fl-bk-1");
        cancelledBooking.setUserId("user-1");
        cancelledBooking.setFlightId("flight-01");
        cancelledBooking.setStatus(BookingStatus.CANCELLED);

        when(reviewRepository.findByUserIdAndTargetId("user-1", "flight-01")).thenReturn(Optional.empty());
        when(bookingRepository.findByIdAndUserId("fl-bk-1", "user-1")).thenReturn(Optional.of(cancelledBooking));
        when(reviewRepository.save(any(Review.class))).thenAnswer(inv -> inv.getArgument(0));

        Review result = reviewService.createReview(
                "user-1", "Aarav Sharma", ReviewTargetType.FLIGHT,
                "flight-01", "SmartJet 101", 4.0,
                4.0, 4.0, 4.0,
                "Cancelled trip", "Cancelled flight should not earn verified purchase badge.",
                "fl-bk-1"
        );

        assertThat(result.isVerifiedPurchase()).isFalse();
        assertThat(result.getBookingId()).isNull();
    }
}
