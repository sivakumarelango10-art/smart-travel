package com.smarttravel.modules.hotel.ai;

import java.util.List;

/**
 * Abstraction for MongoDB Atlas Model API (Voyage AI embeddings & reranking at ai.mongodb.com).
 */
public interface MongoAiModelClient {

    boolean isConfigured();

    String getEmbeddingModel();

    String getRerankModel();

    /**
     * Generates embedding vectors for input texts in the same input order.
     *
     * @param texts     texts to embed
     * @param inputType "query" or "document"
     * @return ordered list of dense embedding vectors
     */
    List<double[]> embedTexts(List<String> texts, String inputType);

    /**
     * Cross-attention reranking via /v1/rerank.
     *
     * @param query     natural-language user query
     * @param documents candidate document strings
     * @param topK      max results to return
     * @return descending relevance hits referencing input document indices
     */
    List<RerankHit> rerank(String query, List<String> documents, int topK);

    record RerankHit(int index, double relevanceScore) {
    }
}
