package com.smarttravel.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexField;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MongoIndexConfigTest {

    @Test
    @DisplayName("MongoIndexConfig drops obsolete confirmationNumber index and ensures hotel_bookings expiration index")
    void testDropsObsoleteHotelBookingIndexAndEnsuresExpirationIndex() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        IndexOperations hotelBookingOps = mock(IndexOperations.class);
        IndexOperations defaultOps = mock(IndexOperations.class);

        when(mongoTemplate.collectionExists(anyString())).thenReturn(true);
        when(mongoTemplate.indexOps(anyString())).thenAnswer(inv -> {
            String name = inv.getArgument(0);
            return "hotel_bookings".equals(name) ? hotelBookingOps : defaultOps;
        });

        IndexInfo brokenConfIndex = new IndexInfo(
                List.of(IndexField.create("confirmationNumber", Sort.Direction.ASC)),
                "idx_hotel_booking_conf_unique",
                true,
                false,
                ""
        );
        when(hotelBookingOps.getIndexInfo()).thenReturn(List.of(brokenConfIndex));
        when(defaultOps.getIndexInfo()).thenReturn(List.of());

        MongoIndexConfig config = new MongoIndexConfig(mongoTemplate, null);
        config.ensureIndexes();

        verify(hotelBookingOps).dropIndex("idx_hotel_booking_conf_unique");

        ArgumentCaptor<Index> hotelIndexCaptor = ArgumentCaptor.forClass(Index.class);
        verify(hotelBookingOps, org.mockito.Mockito.atLeastOnce()).ensureIndex(hotelIndexCaptor.capture());

        List<Index> createdHotelIndexes = hotelIndexCaptor.getAllValues();
        assertFalse(
                createdHotelIndexes.stream().anyMatch(idx -> idx.getIndexKeys().containsKey("confirmationNumber")),
                "Must never recreate unique index on nonexistent confirmationNumber field"
        );
        assertTrue(
                createdHotelIndexes.stream().anyMatch(idx ->
                        idx.getIndexKeys().containsKey("status") && idx.getIndexKeys().containsKey("expiresAt")),
                "Must ensure {status:1, expiresAt:1} index on hotel_bookings for hold expiration"
        );
    }

    @Test
    @DisplayName("MongoIndexConfig ensures payment_webhook_events and flight_status_histories indexes")
    void testEnsuresWebhookAndStatusHistoryIndexes() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        IndexOperations ops = mock(IndexOperations.class);
        when(mongoTemplate.collectionExists(anyString())).thenReturn(true);
        when(mongoTemplate.indexOps(anyString())).thenReturn(ops);
        when(ops.getIndexInfo()).thenReturn(List.of());

        MongoIndexConfig config = new MongoIndexConfig(mongoTemplate, null);
        config.ensureIndexes();

        verify(mongoTemplate, org.mockito.Mockito.atLeastOnce()).indexOps("payment_webhook_events");
        verify(mongoTemplate, org.mockito.Mockito.atLeastOnce()).indexOps("flight_status_histories");
        verify(mongoTemplate, org.mockito.Mockito.atLeastOnce()).indexOps("push_subscriptions");
        verify(ops, org.mockito.Mockito.atLeastOnce()).ensureIndex(any(Index.class));
    }
}
