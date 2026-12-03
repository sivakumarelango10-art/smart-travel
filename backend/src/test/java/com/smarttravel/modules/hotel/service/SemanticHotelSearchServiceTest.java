package com.smarttravel.modules.hotel.service;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.modules.hotel.ai.MongoAiModelClient;
import com.smarttravel.modules.hotel.ai.MongoAiModelClient.RerankHit;
import com.smarttravel.modules.hotel.dto.SemanticHotelSearchResponse;
import com.smarttravel.modules.hotel.model.Hotel;
import com.smarttravel.modules.hotel.model.HotelAddress;
import com.smarttravel.modules.hotel.model.RoomCategory;
import com.smarttravel.modules.hotel.model.RoomType;
import com.smarttravel.modules.hotel.model.VirtualTour;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SemanticHotelSearchServiceTest {

    @Test
    @DisplayName("Rejects blank semantic query with BadRequestException")
    void testRejectsBlankQuery() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        MongoAiModelClient aiClient = mock(MongoAiModelClient.class);
        SemanticHotelSearchServiceImpl service = new SemanticHotelSearchServiceImpl(mongoTemplate, aiClient);

        assertThrows(BadRequestException.class,
                () -> service.searchAndRerank("   ", null, null, null, null, false, 10));
    }

    @Test
    @DisplayName("Uses Voyage embeddings + rerank for large catalogs and caches catalog embeddings across queries")
    void testTwoStageEmbeddingAndRerankWithCaching() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        MongoAiModelClient aiClient = mock(MongoAiModelClient.class);

        List<Hotel> largeCatalog = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            largeCatalog.add(buildHotel("h-" + i, "Hotel " + i, "Mumbai", "BOM", i == 12 ? 5 : 3,
                    i == 12 ? List.of("Infinity Pool", "Spa") : List.of("WiFi"), i == 12));
        }
        when(mongoTemplate.find(any(Query.class), eq(Hotel.class))).thenReturn(largeCatalog);
        when(aiClient.isConfigured()).thenReturn(true);
        when(aiClient.getEmbeddingModel()).thenReturn("voyage-3.5-lite");
        when(aiClient.getRerankModel()).thenReturn("rerank-2.5-lite");

        when(aiClient.embedTexts(anyList(), eq("document"))).thenAnswer(inv -> {
            List<String> docs = inv.getArgument(0);
            List<double[]> vectors = new ArrayList<>(docs.size());
            for (String d : docs) {
                vectors.add(d.contains("Infinity Pool") ? new double[]{1.0, 0.0} : new double[]{0.0, 1.0});
            }
            return vectors;
        });
        when(aiClient.embedTexts(anyList(), eq("query"))).thenReturn(List.of(new double[]{1.0, 0.0}));
        when(aiClient.rerank(anyString(), anyList(), anyInt())).thenAnswer(inv -> {
            List<String> docs = inv.getArgument(1);
            int targetIdx = 0;
            for (int i = 0; i < docs.size(); i++) {
                if (docs.get(i).contains("Infinity Pool")) {
                    targetIdx = i;
                    break;
                }
            }
            return List.of(new RerankHit(targetIdx, 0.9625));
        });

        SemanticHotelSearchServiceImpl service = new SemanticHotelSearchServiceImpl(mongoTemplate, aiClient);
        SemanticHotelSearchResponse first = service.searchAndRerank(
                "luxury pool spa hotel near BOM airport with breakfast", null, null, null, null, false, 5);

        assertTrue(first.aiPowered());
        assertEquals("VOYAGE_EMBEDDING_RERANK", first.mode());
        assertEquals("h-12", first.results().get(0).hotel().getId());
        assertEquals(0.9625, first.results().get(0).relevanceScore(), 1e-4);
        assertTrue(first.results().get(0).matchReasons().contains("Infinity Pool"));
        assertTrue(first.results().get(0).matchReasons().contains("Breakfast Included"));

        // Second search uses cached catalog embeddings (no additional document batch embedding calls)
        service.searchAndRerank("quiet stay near airport", null, null, null, null, false, 5);
        verify(aiClient, times(1)).embedTexts(anyList(), eq("document"));
    }

    @Test
    @DisplayName("Falls back gracefully to LEXICAL_FALLBACK when MongoDB AI fails or key is absent")
    void testFallbackToLexicalWhenAiUnavailableOrErrors() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        MongoAiModelClient aiClient = mock(MongoAiModelClient.class);

        Hotel spaResort = buildHotel("h-spa", "Zen Spa Resort", "Goa", "GOI", 5, List.of("Spa", "Pool", "Beach"), true);
        Hotel cityInn = buildHotel("h-inn", "Business City Inn", "Delhi", "DEL", 3, List.of("WiFi", "Desk"), false);

        when(mongoTemplate.find(any(Query.class), eq(Hotel.class))).thenReturn(List.of(cityInn, spaResort));
        when(aiClient.isConfigured()).thenReturn(true);
        when(aiClient.getEmbeddingModel()).thenReturn("voyage-3.5-lite");
        when(aiClient.getRerankModel()).thenReturn("rerank-2.5-lite");
        when(aiClient.rerank(anyString(), anyList(), anyInt())).thenThrow(new IllegalStateException("Simulated timeout"));

        SemanticHotelSearchServiceImpl service = new SemanticHotelSearchServiceImpl(mongoTemplate, aiClient);
        SemanticHotelSearchResponse res = service.searchAndRerank("beach spa pool resort in goa", null, null, null, null, false, 5);

        assertFalse(res.aiPowered());
        assertEquals("LEXICAL_FALLBACK", res.mode());
        assertEquals(2, res.results().size());
        assertEquals("h-spa", res.results().get(0).hotel().getId());
    }

    @Test
    @DisplayName("Rejects oversized semantic query (>300 chars) and rate-limits excessive AI bursts cleanly")
    void testRejectsOversizedQueryAndRateLimitsAiCalls() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        MongoAiModelClient aiClient = mock(MongoAiModelClient.class);
        SemanticHotelSearchServiceImpl service = new SemanticHotelSearchServiceImpl(mongoTemplate, aiClient);

        assertThrows(BadRequestException.class,
                () -> service.searchAndRerank("a".repeat(301), null, null, null, null, false, 5, "1.2.3.4"));

        Hotel h = buildHotel("h-1", "Airport Stay", "Delhi", "DEL", 5, List.of("Spa"), true);
        when(mongoTemplate.find(any(Query.class), eq(Hotel.class))).thenReturn(List.of(h));
        when(aiClient.isConfigured()).thenReturn(true);
        when(aiClient.getEmbeddingModel()).thenReturn("voyage-3.5-lite");
        when(aiClient.getRerankModel()).thenReturn("rerank-2.5-lite");
        when(aiClient.rerank(anyString(), anyList(), anyInt())).thenReturn(List.of(new RerankHit(0, 0.9)));

        for (int i = 0; i < 12; i++) {
            assertTrue(service.searchAndRerank("query " + i, null, null, null, null, false, 5, "9.9.9.9").aiPowered());
        }
        SemanticHotelSearchResponse throttled = service.searchAndRerank("query 13", null, null, null, null, false, 5, "9.9.9.9");
        assertFalse(throttled.aiPowered());
        assertEquals("LEXICAL_FALLBACK", throttled.mode());
    }

    private static Hotel buildHotel(String id, String name, String city, String airport, int stars, List<String> amenities, boolean breakfast) {
        return Hotel.builder()
                .id(id)
                .name(name)
                .address(HotelAddress.builder().city(city).country("India").line1("Main Road").build())
                .nearestAirportCode(airport)
                .starRating(stars)
                .baseNightlyRate(new BigDecimal(stars >= 5 ? "9500" : "3500"))
                .averageRating(stars >= 5 ? 4.8 : 3.9)
                .amenities(amenities)
                .virtualTour(VirtualTour.builder().enabled(true).panoramaUrl("https://example.com/pano.jpg").build())
                .roomTypes(List.of(RoomType.builder()
                        .id("rm-1")
                        .name("Deluxe")
                        .category(RoomCategory.DELUXE)
                        .breakfastIncluded(breakfast)
                        .refundable(true)
                        .nightlyRate(new BigDecimal("9500"))
                        .build()))
                .active(true)
                .build();
    }
}
