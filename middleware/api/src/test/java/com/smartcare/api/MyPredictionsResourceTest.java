package com.smartcare.api;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.smartcare.api.ownership.AssignmentId;
import com.smartcare.api.persistence.DeviceOwnershipRepository;
import com.smartcare.api.persistence.MlPrediction;
import com.smartcare.api.persistence.MlPredictionRepository;
import com.smartcare.api.persistence.SchemaInitializer;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.security.AuthenticatedIdentity;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MyPredictionsResourceTest {

    private static MongoClient client;
    private static MongoDatabase database;

    private MlPredictionRepository predictions;
    private DeviceOwnershipRepository ownership;
    private MyPredictionsResource resource;

    @BeforeAll
    static void connect() {
        client = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://localhost:27017"))
                .applyToClusterSettings(b -> b.serverSelectionTimeout(2, TimeUnit.SECONDS)).build());
        try {
            client.getDatabase("admin").runCommand(new Document("ping", 1));
        } catch (RuntimeException e) {
            Assumptions.abort("MongoDB not reachable at localhost:27017");
        }
        database = client.getDatabase("smartcare_test_predictions_" + UUID.randomUUID().toString().replace("-", ""));
    }

    @AfterAll
    static void close() {
        try {
            if (database != null) {
                database.drop();
            }
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    @BeforeEach
    void reset() {
        database.drop();
        MongoProvider provider = new MongoProvider() {
            @Override public MongoDatabase database() { return database; }
        };
        SchemaInitializer schema = new SchemaInitializer(provider);
        schema.ensureReady();
        predictions = new MlPredictionRepository(provider, schema);
        ownership = new DeviceOwnershipRepository(provider);
        resource = new MyPredictionsResource(ownership, predictions);
        // The fixtures are inside the default window: the last 24 h before this "now".
        resource.clock = Clock.fixed(Instant.parse("2026-01-01T12:00:00Z"), ZoneOffset.UTC);
    }

    @Test
    void predictionsArePagedNewestFirstInsideTheWindow() {
        insertOwnership("dev-a", "patient-A", Instant.parse("2025-12-01T00:00:00Z"), null);
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < 5; i++) {
            insertPrediction("p" + i, "dev-a", "patient-A", base.plusSeconds(i));
        }
        insertPrediction("old", "dev-a", "patient-A", base.minusSeconds(86_400 * 2));
        var patient = request(identity("patient-A", "PATIENT"));
        JsonObject first = body(resource.get(patient, null, null, "2", null));
        assertEquals(List.of("p4", "p3"), ids(first));
        JsonObject second = body(resource.get(patient, null, null, "2", first.getString("nextCursor")));
        assertEquals(List.of("p2", "p1"), ids(second));
        JsonObject last = body(resource.get(patient, null, null, "2", second.getString("nextCursor")));
        assertEquals(List.of("p0"), ids(last));
        assertTrue(last.isNull("nextCursor"));
        assertEquals(400, resource.get(patient, "2025-12-01T00:00:00Z", null, null, null).getStatus());
        assertEquals(400, resource.get(patient, null, null, "0", null).getStatus());
        assertEquals(400, resource.get(patient, null, null, null, "not-a-cursor").getStatus());
    }

    private static List<String> ids(JsonObject body) {
        return body.getJsonArray("predictions").stream()
                .map(value -> value.asJsonObject().getString("predictionId")).toList();
    }

    @Test
    void patientSeesOnlyTheirOwnPredictionsEvenOnAReassignedDevice() {
        Instant t0 = Instant.parse("2026-11-01T00:00:00Z");
        Instant t1 = Instant.parse("2026-11-10T00:00:00Z");
        insertOwnership("dev-a", "patient-A", t0, null);
        // A shared device: patient-A held it, then it was reassigned to patient-B.
        insertOwnership("dev-shared", "patient-A", t0, t1);
        insertOwnership("dev-shared", "patient-B", t1, null);
        insertPrediction("pa1", "dev-a", "patient-A");
        insertPrediction("ps-a", "dev-shared", "patient-A");
        insertPrediction("ps-b", "dev-shared", "patient-B");

        JsonObject a = body(resource.get(request(identity("patient-A", "PATIENT")), null, null, null, null));
        assertTrue(a.getBoolean("experimental"));
        assertEquals("shadow", a.getString("mode"));
        assertEquals(Set.of("pa1", "ps-a"), predictionIds(a));
        for (var value : a.getJsonArray("predictions")) {
            JsonObject row = value.asJsonObject();
            assertFalse(row.getBoolean("clinicalAlert"));
            assertFalse(row.containsKey("patientId"));
            assertFalse(row.containsKey("assignmentId"));
        }

        // The reassigned device's patient-B prediction must never appear for patient-A, and vice versa.
        JsonObject b = body(resource.get(request(identity("patient-B", "PATIENT")), null, null, null, null));
        assertEquals(Set.of("ps-b"), predictionIds(b));
    }

    @Test
    void unauthenticatedRequestIsUnauthorized() {
        Response response = resource.get(request(null), null, null, null, null);
        assertEquals(401, response.getStatus());
        assertEquals("no-store", response.getHeaderString("Cache-Control"));
    }

    @Test
    void nonPatientRolesAreForbidden() {
        for (String role : new String[] {"PROFESSIONAL", "ADMIN"}) {
            assertEquals(403, resource.get(request(identity("actor", role)), null, null, null, null).getStatus());
        }
    }

    @Test
    void patientWithoutDevicesReceivesAnEmptyList() {
        assertTrue(body(resource.get(request(identity("patient-empty", "PATIENT")), null, null, null, null))
                .getJsonArray("predictions").isEmpty());
    }

    private void insertOwnership(String deviceId, String patientId, Instant from, Instant to) {
        database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP).insertOne(
                new Document("deviceId", deviceId).append("patientId", patientId)
                        .append("validFrom", Date.from(from))
                        .append("validTo", to == null ? null : Date.from(to)));
    }

    private void insertPrediction(String predictionId, String deviceId, String patientId) {
        insertPrediction(predictionId, deviceId, patientId, Instant.parse("2026-01-01T00:00:00Z"));
    }

    private void insertPrediction(String predictionId, String deviceId, String patientId, Instant createdAt) {
        predictions.save(new MlPrediction(predictionId, deviceId, AssignmentId.of(deviceId, patientId),
                10, 14, 5, 0.3, 0.1, true, "abc", "shadow", false, createdAt));
    }

    private static Set<String> predictionIds(JsonObject body) {
        return body.getJsonArray("predictions").stream()
                .map(v -> v.asJsonObject().getString("predictionId"))
                .collect(Collectors.toSet());
    }

    private static AuthenticatedIdentity identity(String userId, String role) {
        return new AuthenticatedIdentity(userId, role, "csrf-" + userId, Instant.now().plusSeconds(1800));
    }

    private static HttpServletRequest request(AuthenticatedIdentity identity) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, method, args) -> {
                    if ("getAttribute".equals(method.getName())) {
                        return SecurityFilter.IDENTITY_ATTR.equals(args[0]) ? identity : null;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static JsonObject body(Response response) {
        assertEquals(200, response.getStatus(), response.getEntity().toString());
        assertEquals("no-store", response.getHeaderString("Cache-Control"));
        try (var reader = Json.createReader(new StringReader(response.getEntity().toString()))) {
            return reader.readObject();
        }
    }
}
