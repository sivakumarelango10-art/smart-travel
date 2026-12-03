package com.smarttravel.modules.health.controller;

import com.mongodb.client.ListCollectionNamesIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.smarttravel.common.security.CustomUserDetailsService;
import com.smarttravel.common.security.JwtAuthenticationFilter;
import com.smarttravel.common.security.JwtTokenProvider;
import com.smarttravel.common.security.RequestIdFilter;
import com.smarttravel.common.security.SecurityConfig;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = HealthController.class,
        excludeAutoConfiguration = { UserDetailsServiceAutoConfiguration.class }
)
@Import({
        SecurityConfig.class,
        RequestIdFilter.class,
        JwtAuthenticationFilter.class,
        HealthController.class
})
class HealthEndpointSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private MongoTemplate mongoTemplate;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    @DisplayName("Unauthenticated requests to /v1/health/db and all /db aliases must return 401 Unauthorized")
    void testUnauthenticatedDbTelemetryRejected() throws Exception {
        for (String path : List.of("/v1/health/db", "/api/health/db", "/api/v1/health/db", "/health/db")) {
            mockMvc.perform(get(path))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    @WithMockUser(roles = "USER")
    @DisplayName("Non-admin authenticated user must receive 403 Forbidden on /v1/health/db")
    void testCustomerUserForbiddenOnDbTelemetry() throws Exception {
        mockMvc.perform(get("/v1/health/db"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "USER")
    @DisplayName("Customer /v1/health remains minimal and hides environment and latency")
    void testCustomerPublicHealthStaysMinimal() throws Exception {
        when(mongoTemplate.executeCommand(any(Document.class))).thenReturn(new Document("ok", 1.0));

        mockMvc.perform(get("/v1/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.database").value("CONNECTED"))
                .andExpect(jsonPath("$.data.environment").doesNotExist())
                .andExpect(jsonPath("$.data.latencyMs").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("Admin user can access /v1/health/db telemetry")
    @SuppressWarnings("unchecked")
    void testAdminAllowedOnDbTelemetry() throws Exception {
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("ping"))))
                .thenReturn(new Document("ok", 1.0));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("buildInfo"))))
                .thenReturn(new Document("version", "8.0.39"));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("dbStats"))))
                .thenReturn(new Document("objects", 42L).append("indexes", 5));
        when(mongoTemplate.executeCommand(argThat((Document d) -> d != null && d.containsKey("hello"))))
                .thenReturn(new Document("setName", "rs-security-test"));

        MongoDatabase db = mock(MongoDatabase.class);
        ListCollectionNamesIterable names = mock(ListCollectionNamesIterable.class);
        MongoCollection<Document> col = mock(MongoCollection.class);
        when(mongoTemplate.getDb()).thenReturn(db);
        when(db.getName()).thenReturn("smarttravel");
        when(db.listCollectionNames()).thenReturn(names);
        doAnswer(invocation -> {
            Consumer<String> consumer = invocation.getArgument(0);
            List.of("users").forEach(consumer);
            return null;
        }).when(names).forEach(any(Consumer.class));
        when(mongoTemplate.getCollection(anyString())).thenReturn(col);
        when(col.countDocuments()).thenReturn(42L);

        mockMvc.perform(get("/v1/health/db"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("HEALTHY"))
                .andExpect(jsonPath("$.data.replicaSet").value("rs-security-test"));
    }
}
