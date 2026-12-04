package com.smarttravel.modules.review;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.modules.review.model.Review;
import com.smarttravel.modules.review.model.ReviewStatus;
import com.smarttravel.modules.review.model.ReviewTargetType;
import com.smarttravel.modules.review.repository.ReviewRepository;
import com.smarttravel.modules.review.service.LocalReviewMediaStorageServiceImpl;
import com.smarttravel.modules.review.service.ReviewMediaStorageService;
import com.smarttravel.modules.review.service.ReviewServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReviewPhotoUploadTest {

    @Mock
    private ReviewRepository reviewRepository;

    @Mock
    private org.springframework.data.mongodb.core.MongoTemplate mongoTemplate;

    private ReviewMediaStorageService mediaStorageService;
    private ReviewServiceImpl reviewService;

    @TempDir
    Path tempDir;

    private Review sampleReview;

    @BeforeEach
    void setUp() {
        mediaStorageService = new LocalReviewMediaStorageServiceImpl(tempDir.toString());
        reviewService = new ReviewServiceImpl(reviewRepository, mediaStorageService, mongoTemplate);

        sampleReview = Review.builder()
                .id("rev-100")
                .userId("user-alice")
                .userFullName("Alice Johnson")
                .targetType(ReviewTargetType.FLIGHT)
                .targetId("fl-1")
                .targetName("AI-101")
                .rating(4.5)
                .cleanlinessRating(4.0)
                .serviceRating(5.0)
                .valueRating(4.5)
                .title("Great flight experience")
                .body("The crew was attentive and flight was perfectly on time.")
                .status(ReviewStatus.PUBLISHED)
                .photos(new ArrayList<>())
                .build();
    }

    @Test
    @DisplayName("Stores a decoded and re-encoded JPEG with a generated filename")
    void uploadValidPhoto_Success() throws IOException {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));
        when(reviewRepository.save(any(Review.class))).thenAnswer(i -> i.getArgument(0));

        MockMultipartFile file = new MockMultipartFile(
                "file", "cabin_view.jpg", "image/jpeg", createImage("jpeg", 64, 48));

        Review updated = reviewService.attachPhoto("rev-100", "user-alice", file, false);

        assertThat(updated.getPhotos()).hasSize(1);
        assertThat(updated.getPhotos().get(0)).startsWith("/api/v1/reviews/photos/rev_rev-100_");
        assertThat(updated.getPhotos().get(0)).endsWith(".jpg");

        String filename = updated.getPhotos().get(0).substring(updated.getPhotos().get(0).lastIndexOf('/') + 1);
        byte[] storedBytes = mediaStorageService.loadPhoto(filename);
        assertThat(ImageIO.read(new java.io.ByteArrayInputStream(storedBytes))).isNotNull();
    }

    @Test
    @DisplayName("Successfully decodes and re-encodes PNG and WebP images")
    void uploadPngAndWebp_Success() throws IOException {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));
        when(reviewRepository.save(any(Review.class))).thenAnswer(i -> i.getArgument(0));

        MockMultipartFile pngFile = new MockMultipartFile(
                "file", "seat.png", "image/png", createImage("png", 32, 32));
        MockMultipartFile webpFile = new MockMultipartFile(
                "file", "meal.webp", "image/webp", createImage("webp", 32, 32));

        reviewService.attachPhoto("rev-100", "user-alice", pngFile, false);
        Review updated = reviewService.attachPhoto("rev-100", "user-alice", webpFile, false);

        assertThat(updated.getPhotos()).hasSize(2);
        assertThat(updated.getPhotos().get(0)).endsWith(".png");
        assertThat(updated.getPhotos().get(1)).endsWith(".webp");
    }

    @Test
    @DisplayName("Rejects invalid non-image MIME types")
    void uploadInvalidType_ThrowsBadRequest() {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));

        MockMultipartFile textFile = new MockMultipartFile(
                "file", "malicious.txt", "text/plain", "hello world".getBytes());

        assertThatThrownBy(() -> reviewService.attachPhoto("rev-100", "user-alice", textFile, false))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Invalid photo format");
    }

    @Test
    @DisplayName("Rejects oversized photos exceeding 5MB")
    void uploadOversizedPhoto_ThrowsBadRequest() {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));

        byte[] largeBytes = new byte[6 * 1024 * 1024];
        MockMultipartFile largeFile = new MockMultipartFile(
                "file", "large.jpg", "image/jpeg", largeBytes);

        assertThatThrownBy(() -> reviewService.attachPhoto("rev-100", "user-alice", largeFile, false))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("exceeds maximum limit of 5 MB");
    }

    @Test
    @DisplayName("Rejects images whose decoded dimensions exceed the allowed limit")
    void uploadOversizedDimensions_ThrowsBadRequest() throws IOException {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));

        MockMultipartFile largeDimensions = new MockMultipartFile(
                "file", "wide.png", "image/png", createImage("png", 5000, 1));

        assertThatThrownBy(() -> reviewService.attachPhoto("rev-100", "user-alice", largeDimensions, false))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("dimensions");
    }

    @Test
    @DisplayName("Rejects files with valid signatures that cannot be decoded as images")
    void uploadTruncatedImage_ThrowsBadRequest() {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));

        MockMultipartFile truncated = new MockMultipartFile(
                "file",
                "truncated.jpg",
                "image/jpeg",
                new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00, 0x01, 0x02, 0x03, 0x04,
                        0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B, 0x0C});

        assertThatThrownBy(() -> reviewService.attachPhoto("rev-100", "user-alice", truncated, false))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("decodable");
    }

    @Test
    @DisplayName("Rejects photo uploads from users who do not own the review")
    void uploadByNonAuthor_ThrowsBadRequest() {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));

        MockMultipartFile file = new MockMultipartFile(
                "file", "photo.jpg", "image/jpeg", "data".getBytes());

        assertThatThrownBy(() -> reviewService.attachPhoto("rev-100", "attacker-bob", file, false))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("You can only upload photos to your own reviews");
    }

    @Test
    @DisplayName("Allows an admin to upload valid images on behalf of reviews")
    void uploadByAdmin_Success() throws IOException {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));
        when(reviewRepository.save(any(Review.class))).thenAnswer(i -> i.getArgument(0));

        MockMultipartFile file = new MockMultipartFile(
                "file", "admin_audit.jpg", "image/jpeg", createImage("jpeg", 32, 32));

        Review updated = reviewService.attachPhoto("rev-100", "admin-user", file, true);
        assertThat(updated.getPhotos()).hasSize(1);
    }

    @Test
    @DisplayName("Rejects SVG/HTML payloads even when the attacker spoofs image/png")
    void uploadSpoofedMimeMagicBytesMismatch_ThrowsBadRequest() {
        when(reviewRepository.findById("rev-100")).thenReturn(Optional.of(sampleReview));

        MockMultipartFile spoofed = new MockMultipartFile(
                "file", "xss.png", "image/png", "<svg onload=\"alert(1)\"></svg>".getBytes());

        assertThatThrownBy(() -> reviewService.attachPhoto("rev-100", "user-alice", spoofed, false))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("magic bytes");
    }

    private byte[] createImage(String format, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, format, output)) {
            throw new IllegalStateException("No ImageIO writer is available for " + format);
        }
        return output.toByteArray();
    }
}
