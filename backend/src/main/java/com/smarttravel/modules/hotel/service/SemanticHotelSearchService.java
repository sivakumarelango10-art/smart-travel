package com.smarttravel.modules.hotel.service;

import com.smarttravel.modules.hotel.dto.SemanticHotelSearchResponse;

import java.math.BigDecimal;

/**
 * Natural-language semantic hotel discovery & reranking service powered by MongoDB Atlas Voyage AI.
 */
public interface SemanticHotelSearchService {

    SemanticHotelSearchResponse searchAndRerank(
            String query,
            String city,
            String airportCode,
            Integer minStars,
            BigDecimal maxPrice,
            boolean only360,
            int limit
    );

    default SemanticHotelSearchResponse searchAndRerank(
            String query,
            String city,
            String airportCode,
            Integer minStars,
            BigDecimal maxPrice,
            boolean only360,
            int limit,
            String clientRateKey) {
        return searchAndRerank(query, city, airportCode, minStars, maxPrice, only360, limit);
    }
}
