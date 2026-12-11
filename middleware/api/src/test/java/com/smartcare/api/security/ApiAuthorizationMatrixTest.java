package com.smartcare.api.security;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.smartcare.api.AdminIngestionResource;
import com.smartcare.api.CareResource;
import com.smartcare.api.DatabaseHealthSource;
import com.smartcare.api.HealthSource;
import com.smartcare.api.IngestionHealthSource;
import com.smartcare.api.MyPredictionsResource;
import com.smartcare.api.ModelStatus;
import com.smartcare.api.PatientMeasurementsResource;
import com.smartcare.api.SimulationService;
import com.smartcare.api.push.PushFixtures;
import com.smartcare.api.push.PushResource;
import com.smartcare.api.push.PushSubscriptionRepository;
import com.smartcare.api.audit.AuditTrail;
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
import com.smartcare.core.audit.AuditCollection;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.persistence.UserDirectory;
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
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
    private AuditTrail audit;
    private MongoProvider provider;
    private SchemaInitializer schema;
    private MeasurementRepository measurements;
    private MlPredictionRepository predictions;
    private Map<String, AuthenticatedIdentity> sessions;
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
                case AUTHENTICATED -> {
                    Call target = route.target().apply(A);
                    unauthenticated(route, target);
                    for (Caller caller : List.of(PATIENT_A, PRO_P, ADMIN)) {
                        expect(route, caller.label(), caller, target, route.ok(), "experimental", both());
                    }
                }
                case SESSION -> session(route);
                case PATIENT_SELF -> patientSelf(route);
                case PROFESSIONAL_LIST -> professionalList(route);
                case ASSIGNED -> assigned(route);
                case ADMIN -> admin(route);
            }
        }
        // The writes never reached patient B.
        assertNull(database.getCollection(AlertRepository.COLLECTION).find(eq("_id", B.alertId())).first()
                .getDate("acknowledgedAt"), "B's alert was acknowledged");
        assertEquals(List.of(A.patientId() + "/" + A.deviceId()), simulations.started.stream().distinct().toList());
        checkStoredEvents();
        lines.forEach(line -> System.out.println("TASK04-MATRIX | " + line));
        System.out.println("TASK04-MATRIX-SUMMARY api routes=" + ApiAuthorizationMatrix.ROUTES.size()
                + " cases=" + lines.size() + " failures=" + failures.size()
                + " auditEvents=" + database.getCollection(AuditCollection.NAME).countDocuments());
        if (!failures.isEmpty()) {
            fail(failures.size() + " authorization case(s) failed:\n" + String.join("\n", failures));
        }
    }

    @Test
    void anAuditFailureFailsAStateChangeButNotARead() {
        seed();
        MongoClient closed = MongoClients.create("mongodb://localhost:27017");
        closed.close();
        AuditTrail broken = new AuditTrail(closed.getDatabase(database.getName()));
        ApiDispatcher failing = dispatcher(broken);

        Result read = failing.send("GET patients/{patientId}/measurements", PRO_P,
                new Call(Map.of("patientId", A.patientId()), Map.of(), null));
        assertEquals(200, read.status(), read.body());
        assertTrue(read.body().contains(A.deviceId()));
        assertEquals(1, broken.failures(), "the failed read event is counted");

        Result acknowledge = failing.send("POST patients/{patientId}/alerts/{alertId}/acknowledgements", PRO_P,
                new Call(Map.of("patientId", A.patientId(), "alertId", A.alertId()), Map.of(), ApiAuthorizationMatrix.NOTE));
        assertEquals(503, acknowledge.status());
        assertTrue(acknowledge.body().contains("audit_unavailable"), acknowledge.body());
        assertNull(database.getCollection(AlertRepository.COLLECTION).find(eq("_id", A.alertId())).first()
                .getDate("acknowledgedAt"), "the alert was acknowledged without an audit event");

        Result start = failing.send("POST patients/{patientId}/simulations", PRO_P, new Call(Map.of("patientId", A.patientId()),
                Map.of(), "{\"deviceId\":\"" + A.deviceId() + "\",\"scenario\":\"normal\"}"));
        assertEquals(503, start.status());
        assertTrue(simulations.started.isEmpty(), "a simulation started without an audit event");
        // Each write-ahead failure, then the 503 the response filter tried to record: 1 + 2 + 2.
        assertEquals(5, broken.failures());
        assertEquals(0, database.getCollection(AuditCollection.NAME).countDocuments());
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

    private void session(Route route) {
        Call call = route.target().apply(A);
        unauthenticated(route, call);
        for (Caller caller : List.of(PATIENT_A, PATIENT_B, PRO_P, PRO_Q, ADMIN)) {
            expect(route, caller.label(), caller, call, route.ok(), null, both());
            if (route.writes()) {
                expect(route, caller.label() + " missing CSRF", caller, call, null, 403, null, both());
                expect(route, caller.label() + " wrong CSRF", caller, call, "wrong", 403, null, both());
            }
        }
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
            expect(route, "professional P, no CSRF header", PRO_P, route.target().apply(A), null, 403, null, both());
            expect(route, "professional P, Q's CSRF token", PRO_P, route.target().apply(A), PRO_Q.csrfToken(), 403,
                    null, both());
        }
        for (Probe probe : route.probes()) {
            expect(route, probe.name(), PRO_P, probe.call().apply(A, B), probe.expected(), null, B.markers());
        }
        withoutAssignment(() -> expect(route, "professional P, assignment removed", PRO_P, route.target().apply(A),
                403, null, both()));
    }

    private void admin(Route route) {
        unauthenticated(route, route.target().apply(A));
        for (Caller wrongRole : List.of(PATIENT_A, PRO_P)) {
            expect(route, wrongRole.label() + " (wrong role)", wrongRole, route.target().apply(A), 403, null, both());
        }
        expect(route, "admin", ADMIN, route.target().apply(A), route.ok(), marker(route, A), both());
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
        expect(route, name, caller, call, caller.csrfToken(), status, present, absent);
    }

    private void expect(Route route, String name, Caller caller, Call call, String csrfHeader, int status, String present,
                        List<String> absent) {
        Result result = api.send(route.key(), caller, call, csrfHeader);
        List<String> problems = new ArrayList<>();
        if (result.status() != status) problems.add("status " + result.status());
        if (present != null && !result.body().contains(present)) problems.add("missing " + present);
        for (String marker : absent) {
            if (result.body().contains(marker)) problems.add("leaks " + marker);
        }
        int events = checkAudit(route, caller, call, status, result, problems);
        String line = route.key() + " | " + name + " | expected " + status + " | got " + result.status()
                + " | audit events " + events + " | " + (problems.isEmpty() ? "pass" : "FAIL " + String.join(", ", problems));
        lines.add(line);
        if (!problems.isEmpty()) failures.add(line + " | body " + result.body());
    }

    /** The request wrote exactly the events its row expects, about the right actor and patient. */
    private int checkAudit(Route route, Caller caller, Call call, int status, Result result, List<String> problems) {
        List<Document> events = database.getCollection(AuditCollection.NAME).find(eq("requestId", result.requestId()))
                .into(new ArrayList<>());
        int expected = route.events(status);
        if (events.size() != expected) {
            problems.add(events.size() + " audit events instead of " + expected);
            return events.size();
        }
        if (expected == 0) {
            return 0;
        }
        Document event = events.get(0);
        AuthenticatedIdentity identity = caller.sessionId() == null ? null : sessions.get(caller.sessionId());
        String userId = identity == null ? null : identity.userId();
        String patientId = switch (route.access()) {
            case ASSIGNED -> call.path().get("patientId");
            case PATIENT_SELF -> identity != null && Roles.PATIENT.equals(identity.role()) ? userId : null;
            default -> null;
        };
        Document actor = event.get("actor", Document.class);
        Document target = event.get("target", Document.class);
        if (!route.action().equals(event.getString("action"))) problems.add("audit action " + event.getString("action"));
        if (event.getInteger("status") != result.status()) problems.add("audit status " + event.getInteger("status"));
        if (!Objects.equals(userId, actor.getString("userId"))) problems.add("audit actor " + actor.getString("userId"));
        if (!Objects.equals(patientId, target.getString("patientId"))) problems.add("audit patient " + target.getString("patientId"));
        if (!"api".equals(event.getString("service")) || !"web".equals(event.getString("client"))) {
            problems.add("audit service or client " + event.getString("service") + "/" + event.getString("client"));
        }
        return 1;
    }

    /** Every stored event holds the schema fields only: no measurement value, note, session ID or token. */
    private void checkStoredEvents() {
        List<String> secrets = new ArrayList<>(List.of("Reviewed in the authorization matrix", "heartRate", "spo2"));
        for (Caller caller : List.of(PATIENT_A, PATIENT_B, PRO_P, PRO_Q, ADMIN, EXPIRED)) {
            secrets.add(caller.sessionId());
            secrets.add(caller.csrfToken());
        }
        for (Document event : database.getCollection(AuditCollection.NAME).find()) {
            assertEquals(Set.copyOf(AuditCollection.FIELDS), event.keySet(), "fields of " + event.toJson());
            assertEquals(Set.of("userId", "role"), event.get("actor", Document.class).keySet());
            assertEquals(Set.of("type", "id", "patientId"), event.get("target", Document.class).keySet());
            for (String secret : secrets) {
                assertFalse(event.toJson().contains(secret), secret + " stored in " + event.toJson());
            }
        }
        assertEquals(0, audit.failures(), "audit writes failed");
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
        provider = new MongoProvider() {
            @Override public MongoDatabase database() { return database; }
        };
        schema = new SchemaInitializer(provider);
        schema.ensureReady();
        UserDirectory.ensure(database); // IAM's view in production; the API reads names from it
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        user(A.patientId(), A.name(), Roles.PATIENT, now);
        user(B.patientId(), B.name(), Roles.PATIENT, now);
        user("prof-p", "Professional P", Roles.PROFESSIONAL, now);
        user("prof-q", "Professional Q", Roles.PROFESSIONAL, now);
        user("admin-1", "Administrator", Roles.ADMIN, now);
        database.getCollection("assignments").insertOne(new Document(ASSIGNMENT).append("createdAt", Date.from(now)));

        measurements = new MeasurementRepository(provider, schema, null, null);
        SimulationRunRepository runs = new SimulationRunRepository(database);
        predictions = new MlPredictionRepository(provider, schema);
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
        sessions = Map.of(
                PATIENT_A.sessionId(), new AuthenticatedIdentity(A.patientId(), Roles.PATIENT, PATIENT_A.csrfToken(), expires),
                PATIENT_B.sessionId(), new AuthenticatedIdentity(B.patientId(), Roles.PATIENT, PATIENT_B.csrfToken(), expires),
                PRO_P.sessionId(), new AuthenticatedIdentity("prof-p", Roles.PROFESSIONAL, PRO_P.csrfToken(), expires),
                PRO_Q.sessionId(), new AuthenticatedIdentity("prof-q", Roles.PROFESSIONAL, PRO_Q.csrfToken(), expires),
                ADMIN.sessionId(), new AuthenticatedIdentity("admin-1", Roles.ADMIN, ADMIN.csrfToken(), expires));
        audit = new AuditTrail(database);
        api = dispatcher(audit);
    }

    /** The resources of the API WAR over the seeded database, writing to {@code trail}. */
    private ApiDispatcher dispatcher(AuditTrail trail) {
        return new ApiDispatcher(RouteCatalog.discover(CareResource.class), sessions, trail,
                new HealthSource(),
                new DatabaseHealthSource(provider, schema),
                new IngestionHealthSource(provider, schema, new IngestionCounters()),
                new AdminIngestionResource(new IngestionCounters(), trail),
                new PushResource(PushFixtures.config(), new PushSubscriptionRepository(provider, schema), trail),
                new CareResource(new CareRepository(database), measurements, new AlertRepository(database), simulations, trail),
                new PatientMeasurementsResource(measurements),
                new MyPredictionsResource(new DeviceOwnershipRepository(provider), predictions,
                        new CareRepository(database), new ModelStatus()));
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
        public synchronized String start(String patientId, String deviceId, String scenario, Runnable beforeLaunch) {
            beforeLaunch.run();
            started.add(patientId + "/" + deviceId);
            return "started-run";
        }
    }
}
