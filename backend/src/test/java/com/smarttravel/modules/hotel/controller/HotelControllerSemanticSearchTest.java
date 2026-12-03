package com.smarttravel.modules.hotel.controller;

import com.smarttravel.common.security.CustomUserDetailsService;
import com.smarttravel.common.security.JwtAuthenticationFilter;
import com.smarttravel.common.security.JwtTokenProvider;
import com.smarttravel.common.security.RequestIdFilter;
import com.smarttravel.common.security.SecurityConfig;
import com.smarttravel.modules.hotel.dto.SemanticHotelSearchResponse;
import com.smarttravel.modules.hotel.dto.SemanticHotelSearchResponse.SemanticHotelMatch;
import com.smarttravel.modules.hotel.model.Hotel;
import com.smarttravel.modules.hotel.model.HotelAddress;
import com.smarttravel.modules.hotel.service.HotelService;
import com.smarttravel.modules.hotel.service.SemanticHotelSearchService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = HotelController.class,
        excludeAutoConfiguration = { UserDetailsServiceAutoConfiguration.class }
)
@Import({
        SecurityConfig.class,
        RequestIdFilter.class,
        JwtAuthenticationFilter.class,
        HotelController.class
})
class HotelControllerSemanticSearchTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private HotelService hotelService;

    @MockBean
    private SemanticHotelSearchService semanticHotelSearchService;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    @DisplayName("GET /v1/hotels/semantic-search is publicly permitted and returns Voyage AI reranked hotels")
    void testPublicSemanticSearchEndpoint() throws Exception {
        Hotel hotel = Hotel.builder()
                .id("h-01")
                .name("Taj Santacruz Mumbai")
                .address(HotelAddress.builder().city("Mumbai").country("India").build())
                .nearestAirportCode("BOM")
                .starRating(5)
                .baseNightlyRate(new BigDecimal("11000"))
                .averageRating(4.9)
                .build();

        SemanticHotelSearchResponse mockResponse = new SemanticHotelSearchResponse(
                "luxury airport stay with spa",
                "VOYAGE_EMBEDDING_RERANK",
                true,
                "voyage-3.5-lite",
                "rerank-2.5-lite",
                150,
                84L,
                List.of(new SemanticHotelMatch(hotel, 0.91, List.of("Spa", "BOM Airport", "5★ Stay")))
        );

        when(semanticHotelSearchService.searchAndRerank(
                eq("luxury airport stay with spa"),
                any(),
                any(),
                any(),
                any(),
                anyBoolean(),
                anyInt(),
                any()
        )).thenReturn(mockResponse);

        mockMvc.perform(get("/v1/hotels/semantic-search")
                        .param("query", "luxury airport stay with spa"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.aiPowered").value(true))
                .andExpect(jsonPath("$.data.mode").value("VOYAGE_EMBEDDING_RERANK"))
                .andExpect(jsonPath("$.data.results[0].hotel.id").value("h-01"))
                .andExpect(jsonPath("$.data.results[0].relevanceScore").value(0.91));
    }
}
