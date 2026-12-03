package com.smarttravel.modules.hotel.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HttpMongoAiModelClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("isConfigured requires both enabled=true and non-blank API key")
    void testIsConfigured() {
        HttpClient httpClient = mock(HttpClient.class);
        assertFalse(new HttpMongoAiModelClient(objectMapper, httpClient, true, "", "https://ai.mongodb.com", "voyage-3.5-lite", "rerank-2.5-lite", 8).isConfigured());
        assertFalse(new HttpMongoAiModelClient(objectMapper, httpClient, false, "test-token", "https://ai.mongodb.com", "voyage-3.5-lite", "rerank-2.5-lite", 8).isConfigured());
        assertTrue(new HttpMongoAiModelClient(objectMapper, httpClient, true, "test-token", "https://ai.mongodb.com", "voyage-3.5-lite", "rerank-2.5-lite", 8).isConfigured());
    }

    @Test
    @DisplayName("embedTexts preserves input index ordering")
    @SuppressWarnings("unchecked")
    void testEmbedTextsPreservesOrder() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("""
                {
                  "object": "list",
                  "data": [
                    {"index": 1, "embedding": [0.4, 0.5]},
                    {"index": 0, "embedding": [0.1, 0.2]}
                  ]
                }
                """);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        HttpMongoAiModelClient client = new HttpMongoAiModelClient(
                objectMapper, httpClient, true, "test-token", "https://ai.mongodb.com", "voyage-3.5-lite", "rerank-2.5-lite", 8);

        List<double[]> vectors = client.embedTexts(List.of("first", "second"), "document");
        assertEquals(2, vectors.size());
        assertEquals(0.1, vectors.get(0)[0], 1e-6);
        assertEquals(0.4, vectors.get(1)[0], 1e-6);
    }

    @Test
    @DisplayName("rerank sorts hits descending by relevance_score and surfaces non-2xx failure safely")
    @SuppressWarnings("unchecked")
    void testRerankSortingAndFailure() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> okResp = mock(HttpResponse.class);
        when(okResp.statusCode()).thenReturn(200);
        when(okResp.body()).thenReturn("""
                {
                  "object": "list",
                  "data": [
                    {"index": 0, "relevance_score": 0.21},
                    {"index": 2, "relevance_score": 0.94},
                    {"index": 1, "relevance_score": 0.63}
                  ]
                }
                """);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(okResp);

        HttpMongoAiModelClient client = new HttpMongoAiModelClient(
                objectMapper, httpClient, true, "test-token", "https://ai.mongodb.com", "voyage-3.5-lite", "rerank-2.5-lite", 8);

        List<MongoAiModelClient.RerankHit> hits = client.rerank("luxury spa", List.of("a", "b", "c"), 3);
        assertEquals(3, hits.size());
        assertEquals(2, hits.get(0).index());
        assertEquals(0.94, hits.get(0).relevanceScore(), 1e-6);

        HttpResponse<String> errResp = mock(HttpResponse.class);
        when(errResp.statusCode()).thenReturn(401);
        when(errResp.body()).thenReturn("{\"error\":\"Unauthorized\"}");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(errResp);

        assertThrows(IllegalStateException.class, () -> client.rerank("luxury spa", List.of("a"), 1));
    }
}
