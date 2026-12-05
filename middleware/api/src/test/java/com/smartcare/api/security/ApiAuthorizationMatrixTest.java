package com.smartcare.api.security;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.smartcare.api.CareResource;
import com.smartcare.api.DatabaseHealthSource;
import com.smartcare.api.HealthSource;
import com.smartcare.api.IngestionHealthSource;
import com.smartcare.api.MyPredictionsResource;
import com.smartcare.api.PatientMeasurementsResource;
import com.smartcare.api.SimulationService;
import com.smartcare.api.ingestion.IngestionCounters;
import com.smartcare.api.ownership.AssignmentId;
import com.smartcare.api.persistence.AlertRepository;
import com.smartcare.api.persistence.CareRepository;
import com.smartcare.api.persistence.DeviceOwnershipRepository;
import com.smartcare.api.persistence.Measurement;
import com.smartcare.api.persistence.MeasurementRepository;
import com.smartcare.api.persistence.MlPrediction;
import com.smartcare.api.persistence.MlPredictionRepository;
import com.smartcare.api.persistence.SchemaInitializer;
import com.smartcare.api.persistence.SimulationRunRepository;
import com.smartcare.api.security.ApiAuthorizationMatrix.Call;
import com.smartcare.api.security.ApiAuthorizationMatrix.Owner;
import com.smartcare.api.security.ApiAuthorizationMatrix.Probe;
import com.smartcare.api.security.ApiAuthorizationMatrix.Route;
import com.smartcare.api.security.ApiDispatcher.Caller;
import com.smartcare.api.security.ApiDispatcher.Result;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * TASK 04 Phase C: every API route of {@link ApiAuthorizationMatrix}, run through SecurityFilter
 * and the real resources against MongoDB (CI-ONLY on the low-power laptop, where MongoDB is not
 * running). Callers: patient A, patient B, professional P assigned to A only, professional Q
 * assigned to nobody, an admin, an expired session and an anonymous caller. Every case is
 * printed as a {@code TASK04-MATRIX} line for the evidence, and every failing case is reported
 * together at the end.
 */
class ApiAuthorizationMatrixTest {

    private static final Owner A = new Owner("patient-a", "Alice Matrix", "sc-matrix-a", "alert-a", "run-a", "pred-a");
    private static final Owner B = new Owner("patient-b", "Bruno Matrix", "sc-matrix-b", "alert-b", "run-b", "pred-b");
    private static final Caller ANONYMOUS = ApiDispatcher.ANONYMOUS;
    private static final Caller PATIENT_A = new Caller("patient A", "session-a", "csrf-a");
    private static final Caller PATIENT_B = new Caller("patient B", "session-b", "csrf-b");
    private static final Caller PRO_P = new Caller("professional P", "session-p", "csrf-p");
    private static final Caller PRO_Q = new Caller("professional Q", "session-q", "csrf-q");
    private static final Caller ADMIN = new Caller("admin", "session-admin", "csrf-admin");
    private static final Caller EXPIRED = new Caller("expired session", "session-expired", "csrf-expired");
    private static final Document ASSIGNMENT = new Document("professionalId", "prof-p").append("patientId", A.patientId());

    private static MongoClient client;
    private static MongoDatabase database;

    private final List<String> lines = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private ApiDispatcher api;
    private RecordingSimulations simulations;

    @BeforeAll
    static void connect() {
        client = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://localhost:27017"))
                .applyToClusterSettings(settings -> settings.serverSelectionTimeout(2, TimeUnit.SECONDS)).build());
        try {
            client.getDatabase("admin").runCommand(new Document("ping", 1));
        } catch (RuntimeException error) {
            Assumptions.abort("MongoDB not reachable at localhost:27017");
        }
        database = client.getDatabase("smartcare_test_matrix_" + UUID.randomUUID().toString().replace("-", ""));
    }

    @AfterAll
    static void close() {
        try {
            if (database != null) database.drop();
        } finally {
            if (client != null) client.close();
        }
    }

    @Test
    void everyRouteEnforcesItsAccessRule() {
        seed();
        for (Route route : ApiAuthorizationMatrix.ROUTES) {
            switch (route.access()) {
                case PUBLIC -> expect(route, "anonymous", ANONYMOUS, route.target().apply(A), route.ok(), null, both());
                case PATIENT_SELF -> patientSelf(route);
                case PROFESSIONAL_LIST -> professionalList(route);
                case ASSIGNED -> assigned(route);
            }
        }
        // The writes never reached patient B.
        assertNull(database.getCollection(AlertRepository.COLLECTION).find(eq("_id", B.alertId())).first()
                .getDate("acknowledgedAt"), "B's alert was acknowledged");
        assertEquals(List.of(A.patientId() + "/" + A.deviceId()), simulations.started.stream().distinct().toList());
        lines.forEach(line -> System.out.println("TASK04-MATRIX | " + line));
        System.out.println("TASK04-MATRIX-SUMMARY api routes=" + ApiAuthorizationMatrix.ROUTES.size()
                + " cases=" + lines.size() + " failures=" + failures.size());
        if (!failures.isEmpty()) {
            fail(failures.size() + " authorization case(s) failed:\n" + String.join("\n", failures));
        }
    }

    private void patientSelf(Route route) {
        unauthenticated(route, route.target().apply(A));
        for (Caller wrongRole : List.of(PRO_P, PRO_Q, ADMIN)) {
            expect(route, wrongRole.label() + " (wrong role)", wrongRole, route.target().apply(A), 403, null, both());
        }
        expect(route, "patient A, own data", PATIENT_A, route.target().apply(A), route.ok(), marker(route, A), B.markers());
        expect(route, "patient B, own data", PATIENT_B, route.target().apply(B), route.ok(), marker(route, B), A.markers());
        expect(route, "patient A, B's identifiers in the query", PATIENT_A, route.target().apply(B), route.ok(),
                marker(route, A), B.markers());
    }

    private void professionalList(Route route) {
        unauthenticated(route, route.target().apply(A));
        expect(route, "patient A (wrong role)", PATIENT_A, route.target().apply(A), 403, null, both());
        expect(route, "admin (wrong role)", ADMIN, route.target().apply(A), 403, null, both());
        expect(route, "professional P", PRO_P, route.target().apply(A), route.ok(), marker(route, A), B.markers());
        expect(route, "professional Q, nobody assigned", PRO_Q, route.target().apply(A), route.ok(), null, both());
        withoutAssignment(() -> expect(route, "professional P, assignment removed", PRO_P, route.target().apply(A),
                route.ok(), null, both()));
    }

    private void assigned(Route route) {
        unauthenticated(route, route.target().apply(A));
        expect(route, "patient A on A's data (wrong role)", PATIENT_A, route.target().apply(A), 403, null, B.markers());
        expect(route, "patient A on B's data", PATIENT_A, route.target().apply(B), 403, null, B.markers());
        expect(route, "admin (wrong role)", ADMIN, route.target().apply(A), 403, null, both());
        expect(route, "professional P on A's data", PRO_P, route.target().apply(A), route.ok(), marker(route, A), B.markers());
        expect(route, "professional P on B's data", PRO_P, route.target().apply(B), 403, null, B.markers());
        expect(route, "professional Q on A's data", PRO_Q, route.target().apply(A), 403, null, both());
        if (route.writes()) {
            record(route, "professional P, no CSRF header", 403,
                    api.send(route.key(), PRO_P, route.target().apply(A), null), null, both());
            record(route, "professional P, Q's CSRF token", 403,
                    api.send(route.key(), PRO_P, route.target().apply(A), PRO_Q.csrfToken()), null, both());
        }
        for (Probe probe : route.probes()) {
            expect(route, probe.name(), PRO_P, probe.call().apply(A, B), probe.expected(), null, B.markers());
        }
        withoutAssignment(() -> expect(route, "professional P, assignment removed", PRO_P, route.target().apply(A),
                403, null, both()));
    }

    private void unauthenticated(Route route, Call call) {
        expect(route, "anonymous", ANONYMOUS, call, 401, null, both());
        expect(route, "expired session", EXPIRED, call, 401, null, both());
    }

    private void withoutAssignment(Runnable next) {
        database.getCollection("assignments").deleteOne(and(eq("professionalId", "prof-p"), eq("patientId", A.patientId())));
        try {
            next.run();
        } finally {
            database.getCollection("assignments").insertOne(new Document(ASSIGNMENT).append("createdAt", new Date()));
        }
    }

    private void expect(Route route, String name, Caller caller, Call call, int status, String present, List<String> absent) {
        record(route, name, status, api.send(route.key(), caller, call), present, absent);
    }

    private void record(Route route, String name, int status, Result result, String present, List<String> absent) {
        List<String> problems = new ArrayList<>();
        if (result.status() != status) problems.add("status " + result.status());
        if (present != null && !result.body().contains(present)) problems.add("missing " + present);
        for (String marker : absent) {
            if (result.body().contains(marker)) problems.add("leaks " + marker);
        }
        String line = route.key() + " | " + name + " | expected " + status + " | got " + result.status() + " | "
                + (problems.isEmpty() ? "pass" : "FAIL " + String.join(", ", problems));
        lines.add(line);
        if (!problems.isEmpty()) failures.add(line + " | body " + result.body());
    }

    private static String marker(Route route, Owner owner) {
        return route.marker() == null ? null : route.marker().apply(owner);
    }

    private static List<String> both() {
        List<String> markers = new ArrayList<>(A.markers());
        markers.addAll(B.markers());
        return markers;
    }

    private void seed() {
        database.drop();
        MongoProvider provider = new MongoProvider() {
            @Override public MongoDatabase database() { return database; }
        };
        SchemaInitializer schema = new SchemaInitializer(provider);
        schema.ensureReady();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        user(A.patientId(), A.name(), Roles.PATIENT, now);
        user(B.patientId(), B.name(), Roles.PATIENT, now);
        user("prof-p", "Professional P", Roles.PROFESSIONAL, now);
        user("prof-q", "Professional Q", Roles.PROFESSIONAL, now);
        user("admin-1", "Administrator", Roles.ADMIN, now);
        database.getCollection("assignments").insertOne(new Document(ASSIGNMENT).append("createdAt", Date.from(now)));

        MeasurementRepository measurements = new MeasurementRepository(provider, schema, null, null);
        AlertRepository alerts = new AlertRepository(database);
        SimulationRunRepository runs = new SimulationRunRepository(database);
        MlPredictionRepository predictions = new MlPredictionRepository(provider, schema);
        for (Owner owner : List.of(A, B)) {
            database.getCollection(SchemaInitializer.DEVICES).insertOne(new Document("deviceId", owner.deviceId())
                    .append("status", "ENROLLED").append("enrolledAt", Date.from(now.minus(30, ChronoUnit.DAYS)))
                    .append("simulationEnabled", true));
            database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP).insertOne(new Document("deviceId", owner.deviceId())
                    .append("patientId", owner.patientId()).append("validFrom", Date.from(now.minus(30, ChronoUnit.DAYS)))
                    .append("validTo", null));
            Instant at = now.minus(1, ChronoUnit.HOURS);
            measurements.save(new Measurement(owner.deviceId(), "boot-matrix", 1, at, at,
                    72, 97, "good", null, "synced", "simulated", owner.patientId(), 1));
            database.getCollection(AlertRepository.COLLECTION).insertOne(new Document("_id", owner.alertId())
                    .append("patientId", owner.patientId()).append("deviceId", owner.deviceId())
                    .append("bootId", "boot-matrix").append("confirmedSequence", 1L).append("confirmedAt", Date.from(at))
                    .append("anomalyType", "LOW_SPO2").append("source", "rule-detector")
                    .append("acknowledgedAt", null).append("resolvedAt", null));
            runs.start(owner.runId(), owner.patientId(), owner.deviceId(), "normal", 15, now.minus(10, ChronoUnit.MINUTES));
            predictions.save(new MlPrediction(owner.predictionId(), owner.deviceId(),
                    AssignmentId.of(owner.deviceId(), owner.patientId()), 10, 14, 5, 0.3, 0.1, true, "abc", "shadow",
                    false, at));
        }

        simulations = new RecordingSimulations(measurements, runs);
        Instant expires = now.plus(1, ChronoUnit.HOURS);
        Map<String, AuthenticatedIdentity> sessions = Map.of(
                PATIENT_A.sessionId(), new AuthenticatedIdentity(A.patientId(), Roles.PATIENT, PATIENT_A.csrfToken(), expires),
                PATIENT_B.sessionId(), new AuthenticatedIdentity(B.patientId(), Roles.PATIENT, PATIENT_B.csrfToken(), expires),
                PRO_P.sessionId(), new AuthenticatedIdentity("prof-p", Roles.PROFESSIONAL, PRO_P.csrfToken(), expires),
                PRO_Q.sessionId(), new AuthenticatedIdentity("prof-q", Roles.PROFESSIONAL, PRO_Q.csrfToken(), expires),
                ADMIN.sessionId(), new AuthenticatedIdentity("admin-1", Roles.ADMIN, ADMIN.csrfToken(), expires));
        api = new ApiDispatcher(RouteCatalog.discover(CareResource.class), sessions,
                new HealthSource(),
                new DatabaseHealthSource(provider, schema),
                new IngestionHealthSource(provider, schema, new IngestionCounters()),
                new CareResource(new CareRepository(database), measurements, alerts, simulations),
                new PatientMeasurementsResource(measurements),
                new MyPredictionsResource(new DeviceOwnershipRepository(provider), predictions));
    }

    private void user(String userId, String name, String role, Instant at) {
        database.getCollection("users").insertOne(new Document("userId", userId)
                .append("email", userId + "@smartcare.invalid").append("displayName", name)
                .append("passwordHash", "unused-fixture").append("role", role)
                .append("active", true).append("createdAt", Date.from(at)));
    }

    /** Records the start instead of launching the Python simulator. */
    static final class RecordingSimulations extends SimulationService {
        final List<String> started = new ArrayList<>();

        RecordingSimulations(MeasurementRepository measurements, SimulationRunRepository runs) {
            super(measurements, runs);
        }

        @Override
        public synchronized String start(String patientId, String deviceId, String scenario) {
            started.add(patientId + "/" + deviceId);
            return "started-run";
        }
    }
}
