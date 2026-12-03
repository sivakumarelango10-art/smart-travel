package com.smarttravel.audit;

import com.smarttravel.common.response.ApiResponse;
import com.smarttravel.modules.booking.model.BookingStatus;
import com.smarttravel.modules.health.controller.HealthController;
import com.smarttravel.modules.health.dto.DatabaseHealthDetails;
import com.smarttravel.modules.hotel.model.HotelBooking;
import com.smarttravel.modules.hotel.repository.HotelBookingRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Repeatable offline Docker-backed MongoDB integration test (requires Docker Desktop).
 * Validates MongoIndexConfig, multiple HotelBooking insertions without confirmationNumber
 * collisions, and authoritative standalone topology in HealthController without external Atlas DNS.
 */
@SpringBootTest
@ActiveProfiles("local-mongo")
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
class DatabaseHealthTestcontainersIntegrationTest {

    @Container
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8.0");

    @DynamicPropertySource
    static void mongoProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", MONGO::getReplicaSetUrl);
        registry.add("spring.data.mongodb.database", () -> "smarttravel_tc");
    }

    @Autowired
    private HealthController healthController;

    @Autowired
    private HotelBookingRepository hotelBookingRepository;

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("Testcontainers MongoDB 8.0 supports multiple hotel_bookings and authoritative /db telemetry")
    void testMultipleHotelBookingsAndHealthTelemetry() {
        HotelBooking first = HotelBooking.builder()
                .bookingReference("HTL-TC-001")
                .userId("user-1")
                .hotelId("hotel-1")
                .totalAmount(new BigDecimal("5000.00"))
                .status(BookingStatus.PENDING)
                .expiresAt(Instant.now().plusSeconds(900))
                .build();
        HotelBooking second = HotelBooking.builder()
                .bookingReference("HTL-TC-002")
                .userId("user-2")
                .hotelId("hotel-1")
                .totalAmount(new BigDecimal("6000.00"))
                .status(BookingStatus.PENDING)
                .expiresAt(Instant.now().plusSeconds(900))
                .build();

        hotelBookingRepository.saveAll(List.of(first, second));
        assertEquals(2L, hotelBookingRepository.count());

        ResponseEntity<ApiResponse<DatabaseHealthDetails>> response = healthController.getDatabaseHealth();
        assertEquals(200, response.getStatusCode().value());
        DatabaseHealthDetails details = response.getBody().getData();
        assertNotNull(details);
        assertEquals("HEALTHY", details.getStatus());
        assertEquals("smarttravel_tc", details.getDatabaseName());
        assertTrue(details.getCollectionsCount() > 0);
        // Standalone Testcontainers container does not hardcode Atlas replicaSet name
        if (details.getReplicaSet() != null) {
            assertFalseEquals("atlas-8fdw7o-shard-0", details.getReplicaSet());
        } else {
            assertNull(details.getReplicaSet());
        }
    }

    private static void assertFalseEquals(String unexpected, String actual) {
        org.junit.jupiter.api.Assertions.assertNotEquals(unexpected, actual);
    }
}
