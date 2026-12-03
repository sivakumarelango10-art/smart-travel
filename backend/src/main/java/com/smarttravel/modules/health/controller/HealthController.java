package com.smarttravel.modules.health.controller;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import com.mongodb.connection.ServerDescription;
import com.smarttravel.common.response.ApiResponse;
import com.smarttravel.modules.health.dto.DatabaseHealthDetails;
import com.smarttravel.modules.health.dto.HealthResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@RestController
@RequestMapping({"/api/health", "/api/v1/health", "/v1/health", "/health"})
@Tag(name = "Health", description = "System and Database Connectivity Health Checks")
public class HealthController {

    private static final Logger log = LoggerFactory.getLogger(HealthController.class);

    private final MongoTemplate mongoTemplate;
    private final MongoClient mongoClient;

    @Value("${spring.profiles.active:default}")
    private String activeProfile;

    public HealthController(MongoTemplate mongoTemplate) {
        this(mongoTemplate, null);
    }

    @Autowired
    public HealthController(MongoTemplate mongoTemplate,
                            @Autowired(required = false) MongoClient mongoClient) {
        this.mongoTemplate = mongoTemplate;
        this.mongoClient = mongoClient;
    }

    @GetMapping({"/ping", "/live"})
    @Operation(summary = "Fast Liveness Ping", description = "Instant zero-dependency ping to verify web service availability without database overhead.")
    public ResponseEntity<Map<String, Object>> ping() {
        return ResponseEntity.ok(Map.of(
                "status", "UP",
                "service", "SmartTravel Backend",
                "timestamp", Instant.now().toString()
        ));
    }

    @GetMapping
    @Operation(summary = "System Health Check", description = "Returns minimal operational health publicly; includes environment and latency details only for authorized administrators.")
    public ResponseEntity<ApiResponse<HealthResponse>> getHealth() {
        long start = System.currentTimeMillis();
        String dbStatus = checkMongoHealth();
        long latencyMs = System.currentTimeMillis() - start;
        boolean isHealthy = "CONNECTED".equalsIgnoreCase(dbStatus);
        boolean includeInternalDetails = isAdminAuthenticated();

        HealthResponse healthResponse = HealthResponse.builder()
                .status(isHealthy ? "UP" : "DEGRADED")
                .service("SmartTravel Backend")
                .environment(includeInternalDetails ? activeProfile : null)
                .database(dbStatus)
                .latencyMs(includeInternalDetails && isHealthy ? latencyMs : null)
                .timestamp(Instant.now())
                .build();

        String message = isHealthy
                ? (includeInternalDetails
                        ? "SmartTravel Backend is healthy and operational (" + latencyMs + "ms db latency)"
                        : "SmartTravel Backend is healthy and operational")
                : "SmartTravel Backend is running in a degraded state (database disconnected)";

        return ResponseEntity.ok(ApiResponse.success(message, healthResponse));
    }

    @GetMapping("/db")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Comprehensive Database Health & Telemetry (Admin Only)", description = "Returns real-time MongoDB metrics including ping latency, driver-reported replica set topology, collection counts, and index statistics for authorized administrators.")
    public ResponseEntity<ApiResponse<DatabaseHealthDetails>> getDatabaseHealth() {
        long start = System.currentTimeMillis();
        try {
            mongoTemplate.executeCommand(new Document("ping", 1));
            long latencyMs = System.currentTimeMillis() - start;

            MongoDatabase db = mongoTemplate.getDb();
            String dbName = db != null ? db.getName() : null;
            String version = "unknown";
            try {
                Document buildInfo = mongoTemplate.executeCommand(new Document("buildInfo", 1));
                if (buildInfo != null && buildInfo.getString("version") != null) {
                    version = buildInfo.getString("version");
                }
            } catch (Exception ignored) {
            }

            long totalDocs = 0;
            long dataSize = 0;
            long storageSize = 0;
            int totalIndexes = 0;
            long indexSize = 0;
            try {
                Document dbStats = mongoTemplate.executeCommand(new Document("dbStats", 1));
                if (dbStats != null) {
                    totalDocs = dbStats.get("objects") instanceof Number n ? n.longValue() : 0;
                    dataSize = dbStats.get("dataSize") instanceof Number n ? n.longValue() : 0;
                    storageSize = dbStats.get("storageSize") instanceof Number n ? n.longValue() : 0;
                    totalIndexes = dbStats.get("indexes") instanceof Number n ? n.intValue() : 0;
                    indexSize = dbStats.get("indexSize") instanceof Number n ? n.longValue() : 0;
                }
            } catch (Exception ignored) {
            }

            TopologyInfo topology = resolveTopologyInfo();

            Map<String, Long> docCounts = new TreeMap<>();
            List<String> colNames = new ArrayList<>();
            if (db != null) {
                db.listCollectionNames().forEach(colNames::add);
                for (String col : colNames) {
                    docCounts.put(col, mongoTemplate.getCollection(col).countDocuments());
                }
            }

            DatabaseHealthDetails details = DatabaseHealthDetails.builder()
                    .status("HEALTHY")
                    .databaseName(dbName)
                    .mongoVersion(version)
                    .roundTripLatencyMs(latencyMs)
                    .collectionsCount(colNames.size())
                    .totalDocuments(totalDocs)
                    .dataSizeBytes(dataSize)
                    .storageSizeBytes(storageSize)
                    .indexesCount(totalIndexes)
                    .indexSizeBytes(indexSize)
                    .replicaSet(topology.replicaSet())
                    .primaryServer(topology.primaryServer())
                    .collectionDocumentCounts(docCounts)
                    .timestamp(Instant.now())
                    .build();

            return ResponseEntity.ok(ApiResponse.success(
                    "Database is healthy with " + latencyMs + "ms latency across " + colNames.size() + " collections", details));
        } catch (Exception ex) {
            log.error("Database telemetry check failed: {}", ex.getMessage());
            DatabaseHealthDetails degraded = DatabaseHealthDetails.builder()
                    .status("DEGRADED")
                    .roundTripLatencyMs(System.currentTimeMillis() - start)
                    .timestamp(Instant.now())
                    .build();
            return ResponseEntity.ok(ApiResponse.<DatabaseHealthDetails>builder()
                    .success(false)
                    .message("Database connectivity degraded")
                    .data(degraded)
                    .build());
        }
    }

    private TopologyInfo resolveTopologyInfo() {
        String replicaSet = null;
        String primaryServer = null;

        try {
            Document hello = mongoTemplate.executeCommand(new Document("hello", 1));
            if (hello == null || hello.isEmpty()) {
                hello = mongoTemplate.executeCommand(new Document("isMaster", 1));
            }
            if (hello != null) {
                replicaSet = nonBlank(hello.getString("setName"));
                primaryServer = nonBlank(hello.getString("primary"));
            }
        } catch (Exception ex) {
            log.debug("Could not query MongoDB hello topology: {}", ex.getMessage());
        }

        if ((replicaSet == null || primaryServer == null) && mongoClient != null) {
            try {
                for (ServerDescription server : mongoClient.getClusterDescription().getServerDescriptions()) {
                    if (replicaSet == null && server.getSetName() != null && !server.getSetName().isBlank()) {
                        replicaSet = server.getSetName();
                    }
                    if (primaryServer == null && server.isPrimary()) {
                        primaryServer = server.getAddress().toString();
                    }
                }
            } catch (Exception ex) {
                log.debug("Could not inspect MongoClient ClusterDescription: {}", ex.getMessage());
            }
        }

        return new TopologyInfo(replicaSet, primaryServer);
    }

    private boolean isAdminAuthenticated() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }

    private static String nonBlank(String value) {
        return value != null && !value.isBlank() ? value : null;
    }

    private record TopologyInfo(String replicaSet, String primaryServer) {
    }

    private String checkMongoHealth() {
        try {
            Document pingResult = mongoTemplate.executeCommand(new Document("ping", 1));
            if (pingResult != null && pingResult.containsKey("ok")) {
                return "CONNECTED";
            }
            return "UNKNOWN";
        } catch (Exception ex) {
            log.debug("MongoDB health check could not reach database or authenticate: {}", ex.getMessage());
            return "DISCONNECTED";
        }
    }
}
