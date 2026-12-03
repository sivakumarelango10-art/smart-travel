package com.smarttravel.modules.health.controller;

import com.mongodb.client.ListCollectionNamesIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.smarttravel.common.security.CustomUserDetailsService;
import com.smarttravel.common.security.JwtAuthenticationFilter;
import com.smarttravel.common.security.JwtTokenProvider;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.function.Consumer;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = HealthController.class, excludeAutoConfiguration = { UserDetailsServiceAutoConfiguration.class })
@AutoConfigureMockMvc(addFilters = false)
class HealthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private MongoTemplate mongoTemplate;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private CustomUserDetailsService customUserDetailsService;

    @MockBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @Test
    @DisplayName("GET /api/health should return minimal public UP payload without internal env or latency")
    void testGetHealthSuccessMinimalPublic() throws Exception {
        Document pingDoc = new Document("ok", 1.0);
        when(mongoTemplate.executeCommand(any(Document.class))).thenReturn(pingDoc);

        mockMvc.perform(get("/api/health")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("SmartTravel Backend is healthy and operational"))
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.service").value("SmartTravel Backend"))
                .andExpect(jsonPath("$.data.database").value("CONNECTED"))
                .andExpect(jsonPath("$.data.environment").doesNotExist())
                .andExpect(jsonPath("$.data.latencyMs").doesNotExist())
                .andExpect(jsonPath("$.data.timestamp").exists());
    }

    @Test
    @DisplayName("GET /api/v1/health should return DEGRADED status when database is disconnected")
    void testGetV1HealthDegradedWhenDbDisconnected() throws Exception {
        when(mongoTemplate.executeCommand(any(Document.class))).thenThrow(new RuntimeException("mongodb+srv://secret-host timeout"));

        mockMvc.perform(get("/api/v1/health")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("DEGRADED"))
                .andExpect(jsonPath("$.data.service").value("SmartTravel Backend"))
                .andExpect(jsonPath("$.data.database").value("DISCONNECTED"))
                .andExpect(jsonPath("$.data.environment").doesNotExist())
                .andExpect(jsonPath("$.data.latencyMs").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("GET /v1/health as ADMIN includes environment and latency")
    void testGetHealthAdminIncludesDiagnostics() throws Exception {
        when(mongoTemplate.executeCommand(any(Document.class))).thenReturn(new Document("ok", 1.0));

        mockMvc.perform(get("/v1/health")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.environment").exists())
                .andExpect(jsonPath("$.data.latencyMs").isNumber());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("GET /v1/health/db resolves replicaSet dynamically from MongoDB hello command")
    @SuppressWarnings("unchecked")
    void testGetDatabaseHealthDynamicTopology() throws Exception {
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("ping"))))
                .thenReturn(new Document("ok", 1.0));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("buildInfo"))))
                .thenReturn(new Document("version", "8.0.39"));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("dbStats"))))
                .thenReturn(new Document("objects", 120L).append("dataSize", 4096L)
                        .append("storageSize", 2048L).append("indexes", 8).append("indexSize", 1024L));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("hello"))))
                .thenReturn(new Document("setName", "rs-dynamic-cluster").append("primary", "node-0.internal:27017"));

        MongoDatabase db = mock(MongoDatabase.class);
        ListCollectionNamesIterable namesIterable = mock(ListCollectionNamesIterable.class);
        MongoCollection<Document> mockCollection = mock(MongoCollection.class);
        when(mongoTemplate.getDb()).thenReturn(db);
        when(db.getName()).thenReturn("smarttravel_test");
        when(db.listCollectionNames()).thenReturn(namesIterable);
        doAnswer(invocation -> {
            Consumer<String> consumer = invocation.getArgument(0);
            List.of("users", "flights").forEach(consumer);
            return null;
        }).when(namesIterable).forEach(any(Consumer.class));
        when(mongoTemplate.getCollection(anyString())).thenReturn(mockCollection);
        when(mockCollection.countDocuments()).thenReturn(60L);

        mockMvc.perform(get("/v1/health/db").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("HEALTHY"))
                .andExpect(jsonPath("$.data.databaseName").value("smarttravel_test"))
                .andExpect(jsonPath("$.data.replicaSet").value("rs-dynamic-cluster"))
                .andExpect(jsonPath("$.data.primaryServer").value("node-0.internal:27017"))
                .andExpect(jsonPath("$.data.collectionsCount").value(2));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("GET /v1/health/db omits replicaSet when running standalone without setName")
    @SuppressWarnings("unchecked")
    void testGetDatabaseHealthStandaloneOmitsReplicaSet() throws Exception {
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("ping"))))
                .thenReturn(new Document("ok", 1.0));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("buildInfo"))))
                .thenReturn(new Document("version", "8.0.0"));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("dbStats"))))
                .thenReturn(new Document("objects", 0L).append("indexes", 0));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("hello"))))
                .thenReturn(new Document("isWritablePrimary", true));

        MongoDatabase db = mock(MongoDatabase.class);
        ListCollectionNamesIterable namesIterable = mock(ListCollectionNamesIterable.class);
        when(mongoTemplate.getDb()).thenReturn(db);
        when(db.getName()).thenReturn("smarttravel_local");
        when(db.listCollectionNames()).thenReturn(namesIterable);

        mockMvc.perform(get("/v1/health/db").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("HEALTHY"))
                .andExpect(jsonPath("$.data.replicaSet").doesNotExist())
                .andExpect(jsonPath("$.data.primaryServer").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("GET /v1/health/db sanitizes internal connection exceptions when degraded")
    void testGetDatabaseHealthSanitizesError() throws Exception {
        when(mongoTemplate.executeCommand(any(Document.class)))
                .thenThrow(new RuntimeException("mongodb+srv://user:secret@cluster0.internal timeout"));

        mockMvc.perform(get("/v1/health/db").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Database connectivity degraded"))
                .andExpect(jsonPath("$.message", not(containsString("mongodb+srv"))))
                .andExpect(jsonPath("$.data.status").value("DEGRADED"));
    }
}
