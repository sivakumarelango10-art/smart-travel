package com.smarttravel.modules.hotel.service;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.modules.hotel.ai.MongoAiModelClient;
import com.smarttravel.modules.hotel.ai.MongoAiModelClient.RerankHit;
import com.smarttravel.modules.hotel.dto.SemanticHotelSearchResponse;
import com.smarttravel.modules.hotel.dto.SemanticHotelSearchResponse.SemanticHotelMatch;
import com.smarttravel.modules.hotel.model.Hotel;
import com.smarttravel.modules.hotel.model.RoomType;
import com.smarttravel.modules.hotel.seeder.HotelCatalogGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Two-stage Semantic Hotel Search & AI Reranking Service:
 * 1) Stage 1: Retrieves active candidate hotels (optional hard filters) and ranks top semantic matches
 *    using cached catalog + query embeddings via MongoDB Atlas Voyage AI (/v1/embeddings).
 * 2) Stage 2: Refines the top candidate set with cross-attention reranking (/v1/rerank).
 * Falls back cleanly to deterministic multi-token lexical scoring when the API key is absent or upstream errors.
 */
@Service
public class SemanticHotelSearchServiceImpl implements SemanticHotelSearchService {

    private static final Logger log = LoggerFactory.getLogger(SemanticHotelSearchServiceImpl.class);
    private static final int STAGE1_CANDIDATE_CAP = 25;
    private static final int MAX_QUERY_CACHE_SIZE = 200;
    private static final int MAX_QUERY_LENGTH = 300;
    private static final int MAX_AI_REQUESTS_PER_MINUTE_PER_CLIENT = 12;
    private static final int MAX_RATE_BUCKETS = 2048;

    private static final Set<String> STOP_WORDS = Set.of(
            "hotel", "hotels", "stay", "stays", "resort", "resorts", "with", "near", "the", "and",
            "for", "in", "at", "a", "an", "to", "of", "best", "good", "nice", "find", "me"
    );

    private final MongoTemplate mongoTemplate;
    private final MongoAiModelClient aiClient;

    private final Map<String, CachedEmbedding> catalogEmbeddingCache = new ConcurrentHashMap<>();
    private final Map<String, double[]> queryEmbeddingCache = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_QUERY_CACHE_SIZE + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, double[]> eldest) {
                    return size() > MAX_QUERY_CACHE_SIZE;
                }
            }
    );
    private final Map<String, RateBucket> clientAiRateBuckets = new ConcurrentHashMap<>();

    @Autowired
    public SemanticHotelSearchServiceImpl(MongoTemplate mongoTemplate, MongoAiModelClient aiClient) {
        this.mongoTemplate = mongoTemplate;
        this.aiClient = aiClient;
    }

    @Override
    public SemanticHotelSearchResponse searchAndRerank(
            String query,
            String city,
            String airportCode,
            Integer minStars,
            BigDecimal maxPrice,
            boolean only360,
            int limit) {
        return searchAndRerank(query, city, airportCode, minStars, maxPrice, only360, limit, "default");
    }

    @Override
    public SemanticHotelSearchResponse searchAndRerank(
            String query,
            String city,
            String airportCode,
            Integer minStars,
            BigDecimal maxPrice,
            boolean only360,
            int limit,
            String clientRateKey) {
        if (query == null || query.isBlank()) {
            throw new BadRequestException("Semantic search query must not be empty.");
        }

        long startMs = System.currentTimeMillis();
        String trimmedQuery = query.trim();
        if (trimmedQuery.length() > MAX_QUERY_LENGTH) {
            throw new BadRequestException("Semantic search query must not exceed " + MAX_QUERY_LENGTH + " characters.");
        }
        int boundedLimit = Math.max(1, Math.min(limit, 25));

        List<Hotel> candidates = loadCandidateHotels(city, airportCode, minStars, maxPrice, only360);
        if (candidates.isEmpty()) {
            return new SemanticHotelSearchResponse(
                    trimmedQuery,
                    aiClient.isConfigured() ? "NO_CANDIDATES" : "LEXICAL_FALLBACK",
                    false,
                    aiClient.getEmbeddingModel(),
                    aiClient.getRerankModel(),
                    0,
                    System.currentTimeMillis() - startMs,
                    List.of()
            );
        }

        if (aiClient.isConfigured() && allowAiCallForClient(clientRateKey)) {
            try {
                return executeAiPipeline(trimmedQuery, candidates, boundedLimit, startMs);
            } catch (Exception ex) {
                log.warn("Falling back to lexical hotel ranking after MongoDB AI error: {}", ex.getMessage());
            }
        }

        List<SemanticHotelMatch> lexicalMatches = lexicalRank(trimmedQuery, candidates, boundedLimit);
        return new SemanticHotelSearchResponse(
                trimmedQuery,
                "LEXICAL_FALLBACK",
                false,
                aiClient.getEmbeddingModel(),
                aiClient.getRerankModel(),
                candidates.size(),
                System.currentTimeMillis() - startMs,
                lexicalMatches
        );
    }

    private SemanticHotelSearchResponse executeAiPipeline(
            String query,
            List<Hotel> candidates,
            int limit,
            long startMs) {
        Map<String, String> docsByHotelKey = new LinkedHashMap<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            Hotel h = candidates.get(i);
            String key = h.getId() != null ? h.getId() : "idx-" + i;
            docsByHotelKey.put(key, buildHotelDocumentText(h));
        }

        List<Hotel> stage2Pool;
        String mode;
        if (candidates.size() <= STAGE1_CANDIDATE_CAP) {
            stage2Pool = candidates;
            mode = "VOYAGE_RERANK_ONLY";
        } else {
            stage2Pool = retrieveTopByEmbedding(query, candidates, docsByHotelKey, STAGE1_CANDIDATE_CAP);
            mode = "VOYAGE_EMBEDDING_RERANK";
        }

        List<String> stage2Docs = new ArrayList<>(stage2Pool.size());
        for (int i = 0; i < stage2Pool.size(); i++) {
            Hotel h = stage2Pool.get(i);
            String key = h.getId() != null ? h.getId() : "idx-" + i;
            stage2Docs.add(docsByHotelKey.getOrDefault(key, buildHotelDocumentText(h)));
        }

        List<RerankHit> hits = aiClient.rerank(query, stage2Docs, Math.min(limit, stage2Docs.size()));
        if (hits.isEmpty()) {
            throw new IllegalStateException("Empty rerank response");
        }

        List<SemanticHotelMatch> matches = new ArrayList<>(hits.size());
        for (RerankHit hit : hits) {
            Hotel hotel = stage2Pool.get(hit.index());
            double clampedScore = Math.max(0.0, Math.min(1.0, round4(hit.relevanceScore())));
            matches.add(new SemanticHotelMatch(hotel, clampedScore, extractMatchReasons(query, hotel)));
        }

        return new SemanticHotelSearchResponse(
                query,
                mode,
                true,
                aiClient.getEmbeddingModel(),
                aiClient.getRerankModel(),
                candidates.size(),
                System.currentTimeMillis() - startMs,
                matches
        );
    }

    private List<Hotel> retrieveTopByEmbedding(
            String query,
            List<Hotel> candidates,
            Map<String, String> docsByHotelKey,
            int topN) {
        ensureCatalogEmbeddingsCached(candidates, docsByHotelKey);
        double[] queryVector = getOrComputeQueryEmbedding(query);

        List<ScoredHotel> scored = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            Hotel hotel = candidates.get(i);
            String key = hotel.getId() != null ? hotel.getId() : "idx-" + i;
            CachedEmbedding cached = catalogEmbeddingCache.get(key);
            double sim = cached != null ? cosineSimilarity(queryVector, cached.vector()) : 0.0;
            scored.add(new ScoredHotel(hotel, sim));
        }

        scored.sort(Comparator.comparingDouble(ScoredHotel::score).reversed());
        return scored.stream()
                .limit(topN)
                .map(ScoredHotel::hotel)
                .toList();
    }

    private void ensureCatalogEmbeddingsCached(List<Hotel> candidates, Map<String, String> docsByHotelKey) {
        List<String> keysToEmbed = new ArrayList<>();
        List<String> hashesToEmbed = new ArrayList<>();
        List<String> textsToEmbed = new ArrayList<>();

        for (int i = 0; i < candidates.size(); i++) {
            Hotel h = candidates.get(i);
            String key = h.getId() != null ? h.getId() : "idx-" + i;
            String text = docsByHotelKey.get(key);
            String hash = sha256Short(text);
            CachedEmbedding existing = catalogEmbeddingCache.get(key);
            if (existing == null || !existing.contentHash().equals(hash)) {
                keysToEmbed.add(key);
                hashesToEmbed.add(hash);
                textsToEmbed.add(text);
            }
        }

        if (!textsToEmbed.isEmpty()) {
            List<double[]> vectors = aiClient.embedTexts(textsToEmbed, "document");
            for (int i = 0; i < keysToEmbed.size() && i < vectors.size(); i++) {
                catalogEmbeddingCache.put(keysToEmbed.get(i), new CachedEmbedding(hashesToEmbed.get(i), vectors.get(i)));
            }
        }
    }

    private double[] getOrComputeQueryEmbedding(String query) {
        String normalized = query.toLowerCase(Locale.ROOT).trim();
        double[] existing = queryEmbeddingCache.get(normalized);
        if (existing != null) {
            return existing;
        }
        List<double[]> result = aiClient.embedTexts(List.of(query), "query");
        if (result.isEmpty()) {
            throw new IllegalStateException("No embedding returned for query");
        }
        queryEmbeddingCache.put(normalized, result.get(0));
        return result.get(0);
    }

    private boolean allowAiCallForClient(String clientRateKey) {
        String key = (clientRateKey == null || clientRateKey.isBlank()) ? "default" : clientRateKey.trim();
        long currentMinuteBucket = System.currentTimeMillis() / 60_000L;
        if (clientAiRateBuckets.size() > MAX_RATE_BUCKETS) {
            clientAiRateBuckets.clear();
        }
        RateBucket bucket = clientAiRateBuckets.compute(key, (k, existing) -> {
            if (existing == null || existing.minuteBucket() != currentMinuteBucket) {
                return new RateBucket(currentMinuteBucket, new AtomicInteger(1));
            }
            existing.count().incrementAndGet();
            return existing;
        });
        boolean allowed = bucket.count().get() <= MAX_AI_REQUESTS_PER_MINUTE_PER_CLIENT;
        if (!allowed) {
            log.warn("Rate-limited semantic AI lookup for client key '{}'; serving lexical fallback", key);
        }
        return allowed;
    }

    private record RateBucket(long minuteBucket, AtomicInteger count) {
    }

    private List<Hotel> loadCandidateHotels(
            String city,
            String airportCode,
            Integer minStars,
            BigDecimal maxPrice,
            boolean only360) {
        Query mongoQuery = new Query();
        List<Criteria> criteria = new ArrayList<>();
        criteria.add(Criteria.where("active").is(true));

        if (city != null && !city.isBlank()) {
            criteria.add(Criteria.where("address.city")
                    .regex(Pattern.compile(Pattern.quote(city.trim()), Pattern.CASE_INSENSITIVE)));
        }
        if (airportCode != null && !airportCode.isBlank()) {
            criteria.add(Criteria.where("nearestAirportCode").is(airportCode.trim().toUpperCase(Locale.ROOT)));
        }
        if (minStars != null && minStars > 0) {
            criteria.add(Criteria.where("starRating").gte(minStars));
        }
        if (maxPrice != null && maxPrice.compareTo(BigDecimal.ZERO) > 0) {
            criteria.add(Criteria.where("baseNightlyRate").lte(maxPrice));
        }
        if (only360) {
            criteria.add(Criteria.where("virtualTour.enabled").is(true));
        }

        mongoQuery.addCriteria(new Criteria().andOperator(criteria.toArray(new Criteria[0])));
        List<Hotel> found = mongoTemplate.find(mongoQuery, Hotel.class);

        if (found.isEmpty()
                && (city == null || city.isBlank())
                && (airportCode == null || airportCode.isBlank())
                && minStars == null
                && maxPrice == null
                && !only360) {
            return HotelCatalogGenerator.generateAllHotels();
        }
        return found;
    }

    private List<SemanticHotelMatch> lexicalRank(String query, List<Hotel> candidates, int limit) {
        List<String> tokens = extractSearchTokens(query);
        String qLower = query.toLowerCase(Locale.ROOT);

        List<ScoredHotel> scored = new ArrayList<>(candidates.size());
        for (Hotel hotel : candidates) {
            String docLower = buildHotelDocumentText(hotel).toLowerCase(Locale.ROOT);
            double score = 0.0;
            int hits = 0;

            for (String token : tokens) {
                if (docLower.contains(token)) {
                    hits++;
                    if (hotel.getName() != null && hotel.getName().toLowerCase(Locale.ROOT).contains(token)) {
                        score += 2.2;
                    } else if (hotel.getAddress() != null && hotel.getAddress().getCity() != null
                            && hotel.getAddress().getCity().toLowerCase(Locale.ROOT).contains(token)) {
                        score += 2.0;
                    } else {
                        score += 1.2;
                    }
                }
            }

            if (qLower.contains("360") && hotel.getVirtualTour() != null && hotel.getVirtualTour().isEnabled()) {
                score += 1.5;
            }
            if ((qLower.contains("luxury") || qLower.contains("5 star") || qLower.contains("5-star")) && hotel.getStarRating() >= 5) {
                score += 1.5;
            }
            if ((qLower.contains("budget") || qLower.contains("cheap") || qLower.contains("affordable"))
                    && hotel.getBaseNightlyRate() != null && hotel.getBaseNightlyRate().doubleValue() <= 6000) {
                score += 1.5;
            }
            score += (hotel.getAverageRating() / 10.0) + (hits > 0 ? 0.5 : 0.0);

            double normalizedScore = Math.min(0.99, round4(score / Math.max(3.5, tokens.size() * 2.0 + 1.5)));
            scored.add(new ScoredHotel(hotel, normalizedScore));
        }

        scored.sort(Comparator.comparingDouble(ScoredHotel::score).reversed());
        return scored.stream()
                .limit(limit)
                .map(s -> new SemanticHotelMatch(s.hotel(), s.score(), extractMatchReasons(query, s.hotel())))
                .toList();
    }

    static String buildHotelDocumentText(Hotel hotel) {
        StringBuilder sb = new StringBuilder(256);
        if (hotel.getName() != null) sb.append(hotel.getName());
        if (hotel.getAddress() != null) {
            if (hotel.getAddress().getCity() != null) sb.append(" in ").append(hotel.getAddress().getCity());
            if (hotel.getAddress().getCountry() != null) sb.append(", ").append(hotel.getAddress().getCountry());
            if (hotel.getAddress().getLine1() != null) sb.append(" (").append(hotel.getAddress().getLine1()).append(")");
        }
        if (hotel.getNearestAirportCode() != null && !hotel.getNearestAirportCode().isBlank()) {
            sb.append(". Airport: ").append(hotel.getNearestAirportCode());
        }
        sb.append(". ").append(hotel.getStarRating()).append("-star hotel");
        if (hotel.getBaseNightlyRate() != null) {
            sb.append(", base nightly rate ₹").append(hotel.getBaseNightlyRate());
        }
        sb.append(", guest rating ").append(hotel.getAverageRating()).append("/5");
        if (hotel.getVirtualTour() != null && hotel.getVirtualTour().isEnabled()) {
            sb.append(", 360 virtual tour available");
        }
        if (hotel.getAmenities() != null && !hotel.getAmenities().isEmpty()) {
            sb.append(". Amenities: ").append(String.join(", ", hotel.getAmenities()));
        }
        if (hotel.getDescription() != null && !hotel.getDescription().isBlank()) {
            sb.append(". ").append(hotel.getDescription());
        }
        if (hotel.getRoomTypes() != null && !hotel.getRoomTypes().isEmpty()) {
            sb.append(". Rooms: ");
            for (int i = 0; i < hotel.getRoomTypes().size(); i++) {
                RoomType room = hotel.getRoomTypes().get(i);
                if (i > 0) sb.append("; ");
                sb.append(room.getName() != null ? room.getName() : room.getCategory());
                if (room.getBedType() != null) sb.append(" ").append(room.getBedType()).append(" bed");
                if (room.isBreakfastIncluded()) sb.append(" breakfast included");
                if (room.isRefundable()) sb.append(" free cancellation refundable");
                if (room.getNightlyRate() != null) sb.append(" ₹").append(room.getNightlyRate());
            }
        }
        return sb.toString();
    }

    private List<String> extractMatchReasons(String query, Hotel hotel) {
        String qLower = query.toLowerCase(Locale.ROOT);
        Set<String> reasons = new LinkedHashSet<>();

        if (hotel.getAmenities() != null) {
            for (String amenity : hotel.getAmenities()) {
                if (amenity != null && containsAnyWord(qLower, amenity.toLowerCase(Locale.ROOT))) {
                    reasons.add(amenity);
                }
            }
        }
        if (hotel.getAddress() != null && hotel.getAddress().getCity() != null
                && qLower.contains(hotel.getAddress().getCity().toLowerCase(Locale.ROOT))) {
            reasons.add(hotel.getAddress().getCity());
        }
        if (hotel.getNearestAirportCode() != null
                && (qLower.contains("airport") || qLower.contains(hotel.getNearestAirportCode().toLowerCase(Locale.ROOT)))) {
            reasons.add(hotel.getNearestAirportCode() + " Airport");
        }
        if (hotel.getRoomTypes() != null) {
            boolean hasBreakfast = hotel.getRoomTypes().stream().anyMatch(RoomType::isBreakfastIncluded);
            boolean hasRefundable = hotel.getRoomTypes().stream().anyMatch(RoomType::isRefundable);
            if (hasBreakfast && qLower.contains("breakfast")) reasons.add("Breakfast Included");
            if (hasRefundable && (qLower.contains("refund") || qLower.contains("cancel"))) reasons.add("Free Cancellation");
        }
        if (hotel.getVirtualTour() != null && hotel.getVirtualTour().isEnabled()
                && (qLower.contains("360") || qLower.contains("virtual") || qLower.contains("tour"))) {
            reasons.add("360° Virtual Tour");
        }
        if (reasons.size() < 3 && hotel.getStarRating() >= 4) {
            reasons.add(hotel.getStarRating() + "★ Stay");
        }
        if (reasons.size() < 3 && hotel.getAverageRating() >= 4.5) {
            reasons.add("Top Rated (" + hotel.getAverageRating() + ")");
        }
        return reasons.stream().limit(4).toList();
    }

    private static boolean containsAnyWord(String haystack, String phrase) {
        if (haystack.contains(phrase)) return true;
        for (String part : phrase.split("\\s+")) {
            if (part.length() >= 3 && haystack.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> extractSearchTokens(String query) {
        String[] raw = query.toLowerCase(Locale.ROOT).split("[^a-z0-9]+");
        List<String> tokens = new ArrayList<>();
        for (String token : raw) {
            if (token.length() >= 2 && !STOP_WORDS.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static double cosineSimilarity(double[] a, double[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom > 0.0 ? dot / denom : 0.0;
    }

    private static String sha256Short(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception ex) {
            return String.valueOf(input.hashCode());
        }
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private record CachedEmbedding(String contentHash, double[] vector) {
    }

    private record ScoredHotel(Hotel hotel, double score) {
    }
}
