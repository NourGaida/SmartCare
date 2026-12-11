package com.smartcare.api;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.paging.Page;
import com.smartcare.api.paging.PageQuery;
import com.smartcare.api.persistence.AlertRepository;
import com.smartcare.api.persistence.CareRepository;
import com.smartcare.api.persistence.Measurement;
import com.smartcare.api.persistence.MeasurementMapper;
import com.smartcare.api.persistence.MeasurementRepository;
import com.smartcare.api.persistence.SchemaInitializer;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.persistence.UserDirectory;
import com.smartcare.core.security.AuthenticatedIdentity;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 04 Phase B against a real MongoDB: default and explicit windows, the 7-day maximum, the
 * 2000-row cap, complete cursor paging, the streamed CSV export, the {@code status=open} alert
 * rule, and a 50,000-row dataset read with bounded memory.
 */
class BoundedReadsTest {

    private static final Instant NOW = Instant.parse("2026-12-05T12:00:00Z");
    private static final String PATIENT = "patient-bounded";
    private static final String STAFF = "staff-bounded";
    private static MongoClient client;
    private static MongoDatabase database;
    private MeasurementRepository measurements;
    private CareResource care;
    private PatientMeasurementsResource mine;

    @BeforeAll
    static void connect() {
        client = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://localhost:27017"))
                .applyToClusterSettings(settings -> settings.serverSelectionTimeout(2, TimeUnit.SECONDS)).build());
        try { client.getDatabase("admin").runCommand(new Document("ping", 1)); }
        catch (RuntimeException error) { Assumptions.abort("MongoDB not reachable at localhost:27017"); }
        database = client.getDatabase("smartcare_test_bounded_" + UUID.randomUUID().toString().replace("-", ""));
    }

    @AfterAll
    static void close() {
        try { if (database != null) database.drop(); }
        finally { if (client != null) client.close(); }
    }

    @BeforeEach
    void seed() {
        database.drop();
        MongoProvider provider = new MongoProvider() {
            @Override public MongoDatabase database() { return database; }
        };
        SchemaInitializer schema = new SchemaInitializer(provider);
        schema.ensureReady();
        UserDirectory.ensure(database); // IAM's view in production; the API reads names from it
        measurements = new MeasurementRepository(provider, schema, null, null);
        care = new CareResource(new CareRepository(database), measurements, new AlertRepository(database), null,
                new AuditTrail(database));
        care.clock = Clock.fixed(NOW, ZoneOffset.UTC);
        mine = new PatientMeasurementsResource(measurements);
        mine.clock = care.clock;
        database.getCollection("users").insertOne(new Document("userId", PATIENT).append("email", "bounded@smartcare.invalid")
                .append("displayName", "Bounded").append("passwordHash", "unused-fixture").append("role", "PATIENT")
                .append("active", true).append("createdAt", Date.from(NOW)));
        database.getCollection("assignments").insertOne(new Document("professionalId", STAFF)
                .append("patientId", PATIENT).append("createdAt", Date.from(NOW)));
    }

    @Test
    void defaultWindowIsTheLast24HoursNewestFirst() {
        insert("dev-a", 1, NOW.minus(Duration.ofHours(1)));
        insert("dev-a", 2, NOW.minus(Duration.ofHours(23)));
        insert("dev-a", 3, NOW.minus(Duration.ofHours(25)));
        insert("dev-a", 4, NOW.plusSeconds(1));
        for (Response response : List.of(mine.get(patient(), null, null, null, null),
                care.patientMeasurements(staff(), PATIENT, null, null, null, null))) {
            JsonObject body = json(response, 200);
            assertEquals(List.of(NOW.minus(Duration.ofHours(1)).toString(), NOW.minus(Duration.ofHours(23)).toString()),
                    times(body));
            assertEquals("2026-12-04T12:00:00Z", body.getJsonObject("window").getString("from"));
            assertEquals("2026-12-05T12:00:00Z", body.getJsonObject("window").getString("to"));
            assertTrue(body.isNull("nextCursor"));
        }
    }

    @Test
    void explicitWindowIsHalfOpen() {
        Instant start = Instant.parse("2026-11-20T00:00:00Z");
        for (int hour = 0; hour <= 3; hour++) insert("dev-a", hour + 1, start.plus(Duration.ofHours(hour)));
        JsonObject body = json(mine.get(patient(), start.toString(), start.plus(Duration.ofHours(2)).toString(), null, null), 200);
        assertEquals(List.of("2026-11-20T01:00:00Z", "2026-11-20T00:00:00Z"), times(body));
    }

    @Test
    void windowOver7DaysIsRefusedOnEveryWindowedRoute() {
        String from = NOW.minus(Duration.ofDays(8)).toString();
        List<Response> refused = List.of(
                mine.get(patient(), from, null, null, null),
                mine.export(patient(), from, null),
                care.patientMeasurements(staff(), PATIENT, from, null, null, null),
                care.exportPatientMeasurements(staff(), PATIENT, from, null),
                care.patientAlerts(staff(), PATIENT, null, from, null, null, null),
                care.myAlerts(patient(), null, from, null, null, null));
        for (Response response : refused) {
            assertEquals("window_too_large", json(response, 400).getString("error"));
        }
        assertEquals(200, mine.get(patient(), NOW.minus(Duration.ofDays(7)).toString(), null, null, null).getStatus());
    }

    @Test
    void limitDefaultsTo500AndIsCappedAt2000() {
        List<Document> rows = new ArrayList<>();
        for (int i = 1; i <= 2100; i++) rows.add(document("dev-a", i, NOW.minusSeconds(i)));
        database.getCollection("measurements").insertMany(rows);
        assertEquals(500, json(mine.get(patient(), null, null, null, null), 200).getJsonArray("measurements").size());
        JsonObject capped = json(mine.get(patient(), null, null, "5000", null), 200);
        assertEquals(2000, capped.getJsonArray("measurements").size());
        assertFalse(capped.isNull("nextCursor"));
        JsonObject rest = json(mine.get(patient(), null, null, "5000", capped.getString("nextCursor")), 200);
        assertEquals(100, rest.getJsonArray("measurements").size());
        assertTrue(rest.isNull("nextCursor"));
        assertEquals("invalid_limit", json(mine.get(patient(), null, null, "0", null), 400).getString("error"));
        assertEquals("invalid_cursor", json(mine.get(patient(), null, null, null, "forged"), 400).getString("error"));
    }

    @Test
    void cursorPagingReturnsEveryRowExactlyOnceEvenWhenTimestampsTie() {
        // Four devices share every timestamp: only _id orders rows within a tie.
        List<Document> rows = new ArrayList<>();
        for (int second = 0; second < 250; second++) {
            for (int device = 0; device < 4; device++) {
                rows.add(document("dev-" + device, second + 1, NOW.minus(Duration.ofHours(2)).plusSeconds(second)));
            }
        }
        database.getCollection("measurements").insertMany(rows);

        Set<String> seen = new HashSet<>();
        Instant previous = Instant.MAX;
        String cursor = null;
        int pages = 0;
        do {
            Page<Measurement> page = measurements.findPage(PATIENT,
                    PageQuery.windowed(null, null, "7", cursor, care.clock));
            assertTrue(page.rows().size() <= 7);
            for (Measurement row : page.rows()) {
                assertTrue(seen.add(row.deviceId() + "/" + row.sequence()), "duplicate " + row);
                assertFalse(row.acquiredAt().isAfter(previous), "not newest first");
                previous = row.acquiredAt();
            }
            cursor = page.nextCursor();
            pages++;
        } while (cursor != null);
        assertEquals(1000, seen.size());
        assertEquals(143, pages);

        int total = 0;
        String next = null;
        do {
            JsonObject body = json(care.patientMeasurements(staff(), PATIENT, null, null, "300", next), 200);
            total += body.getJsonArray("measurements").size();
            next = body.isNull("nextCursor") ? null : body.getString("nextCursor");
        } while (next != null);
        assertEquals(1000, total);
    }

    @Test
    void exportStreamsTheWholeWindowOldestFirstAcrossPages() throws IOException {
        List<Document> rows = new ArrayList<>();
        for (int i = 1; i <= 2500; i++) rows.add(document("dev-a", i, NOW.minus(Duration.ofHours(3)).plusSeconds(i)));
        rows.add(document("dev-a", 9999, NOW.minus(Duration.ofDays(2))));
        database.getCollection("measurements").insertMany(rows);
        for (Response response : List.of(mine.export(patient(), null, null),
                care.exportPatientMeasurements(staff(), PATIENT, null, null))) {
            assertEquals(200, response.getStatus());
            assertEquals("text/csv;charset=utf-8", response.getMediaType().toString().replace(" ", ""));
            assertEquals("no-store", response.getHeaderString("Cache-Control"));
            String[] lines = csv(response).split("\r\n");
            assertEquals(MeasurementCsv.HEADER.strip(), lines[0]);
            assertEquals(2501, lines.length);
            assertTrue(lines[1].startsWith("\"" + NOW.minus(Duration.ofHours(3)).plusSeconds(1) + "\""), lines[1]);
            assertTrue(lines[2500].startsWith("\"" + NOW.minus(Duration.ofHours(3)).plusSeconds(2500) + "\""));
            assertFalse(String.join("\n", lines).contains(PATIENT));
        }
        assertEquals("\"'=1+1\"", MeasurementCsv.cell("=1+1"));
        assertEquals("\"say \"\"hi\"\"\"", MeasurementCsv.cell("say \"hi\""));
    }

    @Test
    void openAlertsHaveNoTimeWindowAndMatchTheCardCounts() {
        alert("old-open", NOW.minus(Duration.ofDays(30)), null, null);
        alert("old-closed", NOW.minus(Duration.ofDays(20)), NOW.minus(Duration.ofDays(19)), NOW.minus(Duration.ofDays(19)));
        alert("acknowledged-unresolved", NOW.minus(Duration.ofHours(1)), NOW.minus(Duration.ofMinutes(30)), null);
        alert("resolved-unacknowledged", NOW.minus(Duration.ofHours(2)), null, NOW.minus(Duration.ofHours(1)));

        List<String> open = alertIds(json(care.patientAlerts(staff(), PATIENT, "open", null, null, null, null), 200));
        assertEquals(List.of("acknowledged-unresolved", "resolved-unacknowledged", "old-open"), open);
        assertEquals(open, alertIds(json(care.myAlerts(patient(), "open", null, null, null, null), 200)));
        JsonObject card = json(care.patients(staff()), 200).getJsonArray("patients").getJsonObject(0);
        assertEquals(open.size(), card.getInt("needsAcknowledgement"));
        assertEquals(open.size(), card.getInt("openAlerts"));

        JsonObject history = json(care.patientAlerts(staff(), PATIENT, null, null, null, "2", null), 200);
        assertEquals(List.of("acknowledged-unresolved", "resolved-unacknowledged"), alertIds(history));
        assertTrue(history.isNull("window"));
        JsonObject older = json(care.patientAlerts(staff(), PATIENT, "all", null, null, "2", history.getString("nextCursor")), 200);
        assertEquals(List.of("old-closed", "old-open"), alertIds(older));
        assertTrue(older.isNull("nextCursor"));

        assertEquals("invalid_window",
                json(care.patientAlerts(staff(), PATIENT, "open", NOW.minus(Duration.ofDays(1)).toString(), null, null, null), 400)
                        .getString("error"));
        assertEquals("invalid_status", json(care.myAlerts(patient(), "closed", null, null, null, null), 400).getString("error"));
    }

    @Test
    void fiftyThousandRowsArePagedAndExportedWithBoundedMemory() throws IOException {
        int total = 50_000;
        Instant start = NOW.minus(Duration.ofDays(7));
        long stepMillis = Duration.ofDays(7).toMillis() / total;
        long insertStarted = System.nanoTime();
        List<Document> batch = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            batch.add(document("dev-load", i + 1, start.plusMillis(i * stepMillis)));
            if (batch.size() == 5000) {
                database.getCollection("measurements").insertMany(batch);
                batch.clear();
            }
        }
        long insertMs = (System.nanoTime() - insertStarted) / 1_000_000;

        // Control: what the pre-TASK 04 code did, every row of the patient in one list.
        long baseline = settledHeap();
        List<Measurement> everything = new ArrayList<>();
        database.getCollection("measurements").find(new Document("patientId", PATIENT))
                .forEach(row -> everything.add(MeasurementMapper.fromDocument(row)));
        long unboundedDelta = settledHeap() - baseline;
        assertEquals(total, everything.size());
        everything.clear();

        baseline = settledHeap();
        long pagedPeak = 0;
        List<Long> pageMs = new ArrayList<>();
        BitSet sequences = new BitSet(total + 1);
        String cursor = null;
        do {
            long pageStarted = System.nanoTime();
            Page<Measurement> page = measurements.findPage(PATIENT,
                    PageQuery.windowed(start.toString(), NOW.toString(), "2000", cursor, care.clock));
            pageMs.add((System.nanoTime() - pageStarted) / 1_000_000);
            assertTrue(page.rows().size() <= 2000);
            for (Measurement row : page.rows()) {
                assertFalse(sequences.get((int) row.sequence()), "duplicate " + row.sequence());
                sequences.set((int) row.sequence());
            }
            pagedPeak = Math.max(pagedPeak, settledHeap() - baseline);
            cursor = page.nextCursor();
        } while (cursor != null);
        assertEquals(total, sequences.cardinality());

        // Timing pass without heap sampling, then a sampling pass for memory.
        long exportStarted = System.nanoTime();
        HeapSamplingStream timed = new HeapSamplingStream(0, false);
        ((StreamingOutput) mine.export(patient(), start.toString(), NOW.toString()).getEntity()).write(timed);
        long exportMs = (System.nanoTime() - exportStarted) / 1_000_000;
        assertEquals(total + 1, timed.lines);
        HeapSamplingStream sink = new HeapSamplingStream(settledHeap(), true);
        ((StreamingOutput) mine.export(patient(), start.toString(), NOW.toString()).getEntity()).write(sink);
        assertEquals(total + 1, sink.lines);

        long meanPageMs = pageMs.stream().mapToLong(Long::longValue).sum() / pageMs.size();
        long maxPageMs = pageMs.stream().mapToLong(Long::longValue).max().orElse(0);
        System.out.printf("TASK04-EVIDENCE bounded-reads rows=%d insertMs=%d pages=%d limit=2000 firstPageMs=%d "
                        + "meanPageMs=%d maxPageMs=%d exportMs=%d exportBytes=%d unboundedListHeapMB=%.1f "
                        + "pagedPeakHeapMB=%.1f exportPeakHeapMB=%.1f%n",
                total, insertMs, pageMs.size(), pageMs.get(0), meanPageMs, maxPageMs, exportMs, sink.bytes,
                mb(unboundedDelta), mb(pagedPeak), mb(sink.peak));
        // One page holds at most 2000 rows; the old list held all 50,000.
        assertTrue(pagedPeak < unboundedDelta / 2, "paged " + mb(pagedPeak) + " MB vs list " + mb(unboundedDelta) + " MB");
        assertTrue(sink.peak < unboundedDelta / 2, "export " + mb(sink.peak) + " MB vs list " + mb(unboundedDelta) + " MB");
    }

    /** Counts CSV lines and, when sampling, the retained heap about every 256 KB written. */
    private static final class HeapSamplingStream extends OutputStream {
        final long baseline;
        final boolean sampling;
        long bytes, lines, peak, nextSample = 256 * 1024;

        HeapSamplingStream(long baseline, boolean sampling) {
            this.baseline = baseline;
            this.sampling = sampling;
        }

        @Override public void write(int b) {
            bytes++;
            if (b == '\n') lines++;
            if (sampling && bytes >= nextSample) {
                nextSample += 256 * 1024;
                peak = Math.max(peak, settledHeap() - baseline);
            }
        }

        @Override public void write(byte[] buffer, int offset, int length) {
            for (int i = offset; i < offset + length; i++) write(buffer[i]);
        }
    }

    private static long settledHeap() {
        System.gc();
        System.gc();
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static double mb(long bytes) {
        return bytes / (1024.0 * 1024.0);
    }

    private void insert(String device, long sequence, Instant at) {
        database.getCollection("measurements").insertOne(document(device, sequence, at));
    }

    private static Document document(String device, long sequence, Instant at) {
        return MeasurementMapper.toDocument(new Measurement(device, "boot-bounded", sequence, at, at,
                70, 97, "good", null, "synced", "simulated", PATIENT, 1));
    }

    private void alert(String id, Instant confirmedAt, Instant acknowledgedAt, Instant resolvedAt) {
        database.getCollection("alerts").insertOne(new Document("_id", id).append("patientId", PATIENT)
                .append("deviceId", "dev-a").append("bootId", "boot-bounded").append("confirmedSequence", 1L)
                .append("confirmedAt", Date.from(confirmedAt)).append("anomalyType", "LOW_SPO2")
                .append("source", "rule-detector")
                .append("acknowledgedAt", acknowledgedAt == null ? null : Date.from(acknowledgedAt))
                .append("resolvedAt", resolvedAt == null ? null : Date.from(resolvedAt)));
    }

    private static String csv(Response response) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static List<String> times(JsonObject body) {
        return body.getJsonArray("measurements").stream()
                .map(value -> value.asJsonObject().getString("acquiredAtUtc")).toList();
    }

    private static List<String> alertIds(JsonObject body) {
        return body.getJsonArray("alerts").stream().map(value -> value.asJsonObject().getString("id")).toList();
    }

    private static JsonObject json(Response response, int status) {
        assertNotNull(response.getEntity());
        assertEquals(status, response.getStatus(), response.getEntity().toString());
        try (var reader = Json.createReader(new StringReader(response.getEntity().toString()))) {
            return reader.readObject();
        }
    }

    private static HttpServletRequest patient() {
        return request(PATIENT, "PATIENT");
    }

    private static HttpServletRequest staff() {
        return request(STAFF, "PROFESSIONAL");
    }

    private static HttpServletRequest request(String userId, String role) {
        AuthenticatedIdentity identity = new AuthenticatedIdentity(userId, role, "csrf", NOW.plusSeconds(600));
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getAttribute") && SecurityFilter.IDENTITY_ATTR.equals(args[0])) {
                        return identity;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
