package com.smarttravel.modules.review.service;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Local filesystem-backed implementation of ReviewMediaStorageService.
 *
 * Uploads are MIME/signature checked, decoded with a bounded pixel count and
 * re-encoded before persistence. Re-encoding drops untrusted metadata and
 * trailing/polyglot payloads. Files use generated names and CREATE_NEW.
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
    private static final int MAX_IMAGE_DIMENSION = 4096;
    private static final long MAX_IMAGE_PIXELS = 12_000_000L;
    private static final String SAFE_FILENAME_PATTERN =
            "^rev_[A-Za-z0-9_-]*_[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|png|webp)$";

    private final Path storageDirectory;

    public LocalReviewMediaStorageServiceImpl(
            @Value("${smarttravel.review.media-dir:./uploads/reviews}") String storagePath
    ) {
        this.storageDirectory = Paths.get(storagePath).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.storageDirectory);
        } catch (IOException e) {
            throw new IllegalStateException("Could not initialize review media storage", e);
        }
        log.info("Initialized ReviewMediaStorage directory at: {}", this.storageDirectory);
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
        if (contentType == null || !ALLOWED_CONTENT_TYPES.contains(contentType.toLowerCase(Locale.ROOT))) {
            throw new BadRequestException("Invalid photo format. Only JPG, PNG, and WebP images are allowed.");
        }

        byte[] fileBytes;
        try {
            fileBytes = file.getBytes();
        } catch (IOException e) {
            throw new BadRequestException("Unable to read uploaded photo");
        }

        if (fileBytes.length == 0 || fileBytes.length > MAX_FILE_SIZE_BYTES) {
            throw new BadRequestException("Uploaded review photo is empty or exceeds maximum limit of 5 MB");
        }

        String verifiedExtension = verifyImageMagicBytesAndResolveExtension(
                fileBytes, contentType.toLowerCase(Locale.ROOT));
        byte[] sanitizedImageBytes = decodeAndSanitize(fileBytes, verifiedExtension);

        String sanitizedReviewId = reviewId != null
                ? reviewId.replaceAll("[^a-zA-Z0-9_-]", "")
                : "general";
        String uniqueFilename = "rev_" + sanitizedReviewId + "_" + UUID.randomUUID() + verifiedExtension;

        try {
            Path targetPath = this.storageDirectory.resolve(uniqueFilename).normalize();
            if (!targetPath.startsWith(this.storageDirectory)) {
                throw new BadRequestException("Invalid file path encountered during storage");
            }

            // CREATE_NEW prevents an existing path or symlink from being overwritten.
            Files.write(targetPath, sanitizedImageBytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            log.info("Stored sanitized photo for review ID '{}' as '{}'", reviewId, uniqueFilename);
            return uniqueFilename;
        } catch (IOException e) {
            log.error("Failed to store review photo on disk: {}", e.getMessage(), e);
            throw new IllegalStateException("Failed to persist uploaded photo", e);
        }
    }

    private byte[] decodeAndSanitize(byte[] fileBytes, String verifiedExtension) {
        String outputFormat = switch (verifiedExtension) {
            case ".jpg" -> "jpeg";
            case ".png" -> "png";
            case ".webp" -> "webp";
            default -> throw new BadRequestException("Unsupported review photo format");
        };

        try (ImageInputStream imageInput = ImageIO.createImageInputStream(new ByteArrayInputStream(fileBytes))) {
            if (imageInput == null) {
                throw new BadRequestException("Uploaded photo is not a valid, decodable image");
            }

            Iterator<ImageReader> readers = ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) {
                throw new BadRequestException("Uploaded photo is not a supported, decodable image");
            }

            ImageReader reader = readers.next();
            try {
                reader.setInput(imageInput, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);

                if (width <= 0 || height <= 0
                        || width > MAX_IMAGE_DIMENSION
                        || height > MAX_IMAGE_DIMENSION
                        || (long) width * height > MAX_IMAGE_PIXELS) {
                    throw new BadRequestException("Image dimensions exceed the allowed limit");
                }

                String detectedFormat = reader.getFormatName().toLowerCase(Locale.ROOT);
                boolean formatMatches = switch (verifiedExtension) {
                    case ".jpg" -> detectedFormat.contains("jpeg") || detectedFormat.equals("jpg");
                    case ".png" -> detectedFormat.contains("png");
                    case ".webp" -> detectedFormat.contains("webp");
                    default -> false;
                };
                if (!formatMatches) {
                    throw new BadRequestException("Image decoder format does not match the uploaded file type");
                }

                BufferedImage decodedImage = reader.read(0);
                if (decodedImage == null) {
                    throw new BadRequestException("Uploaded photo could not be decoded");
                }

                ByteArrayOutputStream sanitizedOutput = new ByteArrayOutputStream();
                if (!ImageIO.write(decodedImage, outputFormat, sanitizedOutput)) {
                    throw new BadRequestException("The server cannot safely re-encode this image format");
                }

                byte[] sanitizedBytes = sanitizedOutput.toByteArray();
                if (sanitizedBytes.length == 0 || sanitizedBytes.length > MAX_FILE_SIZE_BYTES) {
                    throw new BadRequestException("Sanitized photo exceeds maximum limit of 5 MB");
                }
                return sanitizedBytes;
            } finally {
                reader.dispose();
            }
        } catch (BadRequestException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.debug("Review image decoding failed: {}", e.getMessage());
            throw new BadRequestException("Uploaded photo is not a valid, decodable image");
        }
    }

    @Override
    public byte[] loadPhoto(String filename) {
        if (filename == null || !filename.matches(SAFE_FILENAME_PATTERN)) {
            throw new BadRequestException("Invalid photo filename");
        }

        try {
            Path filePath = this.storageDirectory.resolve(filename).normalize();
            if (!filePath.startsWith(this.storageDirectory)) {
                throw new BadRequestException("Invalid photo request path");
            }
            if (!Files.isRegularFile(filePath) || !Files.isReadable(filePath)) {
                throw new ResourceNotFoundException("Review photo not found");
            }
            return Files.readAllBytes(filePath);
        } catch (IOException e) {
            log.error("Failed to load review photo '{}': {}", filename, e.getMessage(), e);
            throw new IllegalStateException("Could not read review photo", e);
        }
    }

    @Override
    public String getContentType(String filename) {
        if (filename == null || filename.isBlank()) {
            return "image/jpeg";
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return "image/png";
        } else if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return "image/jpeg";
    }

    @Override
    public void deletePhoto(String filename) {
        if (filename == null || !filename.matches(SAFE_FILENAME_PATTERN)) {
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
        if (bytes == null || bytes.length < 12) {
            throw new BadRequestException("Uploaded photo file is invalid or corrupted");
        }

        boolean isJpeg = (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF;
        boolean isPng = (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47
                && bytes[4] == 0x0D && bytes[5] == 0x0A
                && bytes[6] == 0x1A && bytes[7] == 0x0A;
        boolean isWebp = bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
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
