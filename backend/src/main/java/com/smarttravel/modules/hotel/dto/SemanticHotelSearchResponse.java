package com.smarttravel.modules.hotel.dto;

import com.smarttravel.modules.hotel.model.Hotel;

import java.util.List;

/**
 * Response payload for natural-language semantic hotel search and Voyage AI reranking.
 */
public record SemanticHotelSearchResponse(
        String query,
        String mode,
        boolean aiPowered,
        String embeddingModel,
        String rerankModel,
        int totalCandidates,
        long latencyMs,
        List<SemanticHotelMatch> results
) {
    public record SemanticHotelMatch(
            Hotel hotel,
            double relevanceScore,
            List<String> matchReasons
    ) {
    }
}
