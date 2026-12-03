package com.smarttravel.modules.review.service;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.UUID;

/**
 * Local filesystem-backed production-safe implementation of ReviewMediaStorageService.
 * Enforces file type validation, size bounds, safe randomized naming, and path-traversal guards.
 */
@Service
public class LocalReviewMediaStorageServiceImpl implements ReviewMediaStorageService {

    private static final Logger log = LoggerFactory.getLogger(LocalReviewMediaStorageServiceImpl.class);

    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg",
            "image/jpg",
            "image/png",
            "image/webp"
    );

    private static final long MAX_FILE_SIZE_BYTES = 5 * 1024 * 1024; // 5 MB

    private final Path storageDirectory;

    public LocalReviewMediaStorageServiceImpl(
            @Value("${smarttravel.review.media-dir:./uploads/reviews}") String storagePath
    ) {
        this.storageDirectory = Paths.get(storagePath).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.storageDirectory);
            log.info("Initialized ReviewMediaStorage directory at: {}", this.storageDirectory);
        } catch (IOException e) {
            log.error("Could not initialize ReviewMediaStorage directory: {}", this.storageDirectory, e);
        }
    }

    @Override
    public String storePhoto(String reviewId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Uploaded review photo cannot be empty");
        }

        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new BadRequestException("Uploaded review photo exceeds maximum limit of 5 MB");
        }

        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_CONTENT_TYPES.contains(contentType.toLowerCase())) {
            throw new BadRequestException("Invalid photo format. Only JPG, PNG, and WebP images are allowed.");
        }

        byte[] fileBytes;
        try {
            fileBytes = file.getBytes();
        } catch (IOException e) {
            throw new RuntimeException("Failed to read uploaded photo bytes: " + e.getMessage(), e);
        }

        String verifiedExtension = verifyImageMagicBytesAndResolveExtension(fileBytes, contentType.toLowerCase());

        // Clean review ID for safe file prefixing
        String sanitizedReviewId = (reviewId != null ? reviewId.replaceAll("[^a-zA-Z0-9_-]", "") : "general");
        String uniqueFilename = "rev_" + sanitizedReviewId + "_" + UUID.randomUUID() + verifiedExtension;

        try {
            Path targetPath = this.storageDirectory.resolve(uniqueFilename).normalize();

            // Guard against path traversal attacks
            if (!targetPath.startsWith(this.storageDirectory)) {
                throw new BadRequestException("Invalid file path encountered during storage");
            }

            Files.copy(new ByteArrayInputStream(fileBytes), targetPath, StandardCopyOption.REPLACE_EXISTING);
            log.info("Stored photo for review ID '{}' as safe file '{}'", reviewId, uniqueFilename);

            return uniqueFilename;
        } catch (IOException e) {
            log.error("Failed to store review photo on disk: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to persist uploaded photo: " + e.getMessage(), e);
        }
    }

    @Override
    public byte[] loadPhoto(String filename) {
        if (filename == null || filename.isBlank()) {
            throw new BadRequestException("Filename cannot be empty");
        }

        try {
            Path filePath = this.storageDirectory.resolve(filename).normalize();

            // Guard against directory traversal
            if (!filePath.startsWith(this.storageDirectory)) {
                throw new BadRequestException("Invalid photo request path");
            }

            if (!Files.exists(filePath) || !Files.isReadable(filePath)) {
                throw new ResourceNotFoundException("Review photo not found: " + filename);
            }

            return Files.readAllBytes(filePath);
        } catch (IOException e) {
            log.error("Failed to load review photo '{}': {}", filename, e.getMessage(), e);
            throw new RuntimeException("Could not read review photo: " + e.getMessage(), e);
        }
    }

    @Override
    public String getContentType(String filename) {
        if (filename == null || filename.isBlank()) {
            return "image/jpeg";
        }
        String lower = filename.toLowerCase();
        if (lower.endsWith(".png")) {
            return "image/png";
        } else if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return "image/jpeg";
    }

    @Override
    public void deletePhoto(String filename) {
        if (filename == null || filename.isBlank()) {
            return;
        }

        try {
            Path filePath = this.storageDirectory.resolve(filename).normalize();
            if (filePath.startsWith(this.storageDirectory)) {
                Files.deleteIfExists(filePath);
                log.info("Deleted review photo '{}'", filename);
            }
        } catch (IOException e) {
            log.warn("Could not delete review photo '{}': {}", filename, e.getMessage());
        }
    }

    private String verifyImageMagicBytesAndResolveExtension(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length < 4) {
            throw new BadRequestException("Uploaded photo file is invalid or corrupted");
        }

        boolean isJpeg = bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF;

        boolean isPng = bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47
                && bytes[4] == 0x0D
                && bytes[5] == 0x0A
                && bytes[6] == 0x1A
                && bytes[7] == 0x0A;

        boolean isWebp = bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';

        if (isJpeg && (contentType.equals("image/jpeg") || contentType.equals("image/jpg"))) {
            return ".jpg";
        }
        if (isPng && contentType.equals("image/png")) {
            return ".png";
        }
        if (isWebp && contentType.equals("image/webp")) {
            return ".webp";
        }

        throw new BadRequestException("Invalid photo content. File magic bytes do not match an allowed image format.");
    }
}
