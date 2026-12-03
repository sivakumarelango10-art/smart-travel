package com.smarttravel.modules.hotel.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HTTP client for MongoDB Atlas Voyage AI Model API (ai.mongodb.com/v1/embeddings & /v1/rerank).
 */
@Component
public class HttpMongoAiModelClient implements MongoAiModelClient {

    private static final Logger log = LoggerFactory.getLogger(HttpMongoAiModelClient.class);
    private static final int EMBEDDING_BATCH_SIZE = 64;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final boolean enabled;
    private final String apiKey;
    private final String baseUrl;
    private final String embeddingModel;
    private final String rerankModel;
    private final int timeoutSeconds;

    @Autowired
    public HttpMongoAiModelClient(
            ObjectMapper objectMapper,
            @Value("${smarttravel.ai.mongodb.enabled:true}") boolean enabled,
            @Value("${smarttravel.ai.mongodb.api-key:${MONGODB_AI_API_KEY:}}") String apiKey,
            @Value("${smarttravel.ai.mongodb.base-url:https://ai.mongodb.com}") String baseUrl,
            @Value("${smarttravel.ai.mongodb.embedding-model:voyage-3.5-lite}") String embeddingModel,
            @Value("${smarttravel.ai.mongodb.rerank-model:rerank-2.5-lite}") String rerankModel,
            @Value("${smarttravel.ai.mongodb.timeout-seconds:8}") int timeoutSeconds) {
        this(
                objectMapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(Math.max(2, Math.min(timeoutSeconds, 10)))).build(),
                enabled,
                apiKey,
                baseUrl,
                embeddingModel,
                rerankModel,
                timeoutSeconds
        );
    }

    public HttpMongoAiModelClient(
            ObjectMapper objectMapper,
            HttpClient httpClient,
            boolean enabled,
            String apiKey,
            String baseUrl,
            String embeddingModel,
            String rerankModel,
            int timeoutSeconds) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.enabled = enabled;
        this.apiKey = apiKey != null ? apiKey.trim() : "";
        String sanitizedBase = (baseUrl != null && !baseUrl.isBlank()) ? baseUrl.trim() : "https://ai.mongodb.com";
        this.baseUrl = sanitizedBase.endsWith("/") ? sanitizedBase.substring(0, sanitizedBase.length() - 1) : sanitizedBase;
        this.embeddingModel = (embeddingModel != null && !embeddingModel.isBlank()) ? embeddingModel.trim() : "voyage-3.5-lite";
        this.rerankModel = (rerankModel != null && !rerankModel.isBlank()) ? rerankModel.trim() : "rerank-2.5-lite";
        this.timeoutSeconds = Math.max(2, timeoutSeconds);
    }

    @Override
    public boolean isConfigured() {
        return enabled && !apiKey.isBlank();
    }

    @Override
    public String getEmbeddingModel() {
        return embeddingModel;
    }

    @Override
    public String getRerankModel() {
        return rerankModel;
    }

    @Override
    public List<double[]> embedTexts(List<String> texts, String inputType) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        ensureConfigured();

        List<double[]> allVectors = new ArrayList<>(texts.size());
        for (int offset = 0; offset < texts.size(); offset += EMBEDDING_BATCH_SIZE) {
            int end = Math.min(texts.size(), offset + EMBEDDING_BATCH_SIZE);
            List<String> batch = texts.subList(offset, end);
            allVectors.addAll(requestEmbeddingBatch(batch, inputType));
        }
        return allVectors;
    }

    @Override
    public List<RerankHit> rerank(String query, List<String> documents, int topK) {
        if (documents == null || documents.isEmpty() || query == null || query.isBlank()) {
            return List.of();
        }
        ensureConfigured();

        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", rerankModel);
            payload.put("query", query.trim());
            payload.put("documents", documents);
            payload.put("top_k", Math.max(1, Math.min(topK, documents.size())));
            payload.put("return_documents", false);
            payload.put("truncation", true);

            JsonNode root = postJson("/v1/rerank", payload);
            JsonNode data = root.path("data");
            if (!data.isArray()) {
                throw new IllegalStateException("Unexpected /v1/rerank response format");
            }

            List<RerankHit> hits = new ArrayList<>();
            for (JsonNode item : data) {
                int idx = item.path("index").asInt(-1);
                double score = item.path("relevance_score").asDouble(0.0);
                if (idx >= 0 && idx < documents.size()) {
                    hits.add(new RerankHit(idx, score));
                }
            }
            hits.sort(Comparator.comparingDouble(RerankHit::relevanceScore).reversed());
            return hits;
        } catch (Exception ex) {
            log.warn("MongoDB AI /v1/rerank call failed: {}", ex.getMessage());
            throw new IllegalStateException("MongoDB AI rerank request failed", ex);
        }
    }

    private List<double[]> requestEmbeddingBatch(List<String> batch, String inputType) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", embeddingModel);
            payload.put("input", batch);
            if (inputType != null && !inputType.isBlank()) {
                payload.put("input_type", inputType.trim());
            }

            JsonNode root = postJson("/v1/embeddings", payload);
            JsonNode data = root.path("data");
            if (!data.isArray() || data.size() != batch.size()) {
                throw new IllegalStateException("Unexpected /v1/embeddings response size");
            }

            double[][] vectors = new double[batch.size()][];
            for (int i = 0; i < data.size(); i++) {
                JsonNode item = data.get(i);
                int idx = item.has("index") ? item.get("index").asInt(i) : i;
                JsonNode embNode = item.path("embedding");
                if (!embNode.isArray()) {
                    throw new IllegalStateException("Missing embedding array in /v1/embeddings response");
                }
                double[] vector = new double[embNode.size()];
                for (int j = 0; j < embNode.size(); j++) {
                    vector[j] = embNode.get(j).asDouble();
                }
                if (idx >= 0 && idx < batch.size()) {
                    vectors[idx] = vector;
                }
            }

            List<double[]> ordered = new ArrayList<>(batch.size());
            for (double[] vector : vectors) {
                if (vector == null) {
                    throw new IllegalStateException("Incomplete embedding vector list returned by ai.mongodb.com");
                }
                ordered.add(vector);
            }
            return ordered;
        } catch (Exception ex) {
            log.warn("MongoDB AI /v1/embeddings call failed: {}", ex.getMessage());
            throw new IllegalStateException("MongoDB AI embeddings request failed", ex);
        }
    }

    private JsonNode postJson(String path, Map<String, Object> payload) throws Exception {
        String body = objectMapper.writeValueAsString(payload);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + response.statusCode() + " from " + path);
        }
        return objectMapper.readTree(response.body());
    }

    private void ensureConfigured() {
        if (!isConfigured()) {
            throw new IllegalStateException("MongoDB AI Model API is disabled or missing MONGODB_AI_API_KEY");
        }
    }
}
