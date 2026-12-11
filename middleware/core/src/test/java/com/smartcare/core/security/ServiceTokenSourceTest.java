package com.smartcare.core.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** Hot reload of the service token from files, including the rotation overlap window (D2). */
class ServiceTokenSourceTest {

    private static final String A = "token-a-0123456789abcdef0123456789abcdef";
    private static final String B = "token-b-0123456789abcdef0123456789abcdef";
    private static final String C = "token-c-0123456789abcdef0123456789abcdef";
    private static final Duration INTERVAL = Duration.ofSeconds(5);

    @TempDir Path dir;
    private Path current;
    private Path previous;
    private MutableClock clock;
    private final List<LogRecord> logged = new ArrayList<>();
    private final Logger logger = Logger.getLogger(ServiceTokenSource.class.getName());
    private final Handler capture = new Handler() {
        @Override public void publish(LogRecord record) { logged.add(record); }
        @Override public void flush() { }
        @Override public void close() { }
    };

    @BeforeEach
    void setUp() {
        current = dir.resolve("service-token");
        previous = dir.resolve("service-token-previous");
        clock = new MutableClock(Instant.parse("2026-12-06T12:00:00Z"));
        logger.addHandler(capture);
    }

    @AfterEach
    void tearDown() {
        logger.removeHandler(capture);
    }

    private ServiceTokenSource iam() {
        return ServiceTokenSource.create(Map.of(
                SecurityContract.SERVICE_TOKEN_FILE_ENV, current.toString(),
                SecurityContract.SERVICE_TOKEN_PREVIOUS_FILE_ENV, previous.toString())::get, true, clock, INTERVAL);
    }

    private ServiceTokenSource api() {
        return ServiceTokenSource.create(Map.of(
                SecurityContract.SERVICE_TOKEN_FILE_ENV, current.toString())::get, false, clock, INTERVAL);
    }

    private void write(Path file, String value) throws IOException {
        // Same pattern as rotate-service-token.sh: write a temporary file, then rename it.
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temporary, value + "\n");
        Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private void tick() {
        clock.advance(INTERVAL);
    }

    private List<String> severe() {
        return logged.stream().filter(r -> r.getLevel() == Level.SEVERE).map(LogRecord::getMessage).toList();
    }

    @Test
    void rotationOverlapAcceptsNewAndPreviousThenDropsPrevious() throws IOException {
        write(current, A);
        ServiceTokenSource iam = iam();
        ServiceTokenSource api = api();
        assertEquals(A, api.current().value().orElseThrow());
        assertTrue(iam.matches(A));
        assertFalse(iam.matches(B));

        // Step 1: IAM gets B as current and keeps A as previous; the API still sends A.
        write(previous, A);
        write(current, B);
        tick();
        assertTrue(iam.matches(A), "previous token must still work during the overlap");
        assertTrue(iam.matches(B), "new token must already work");
        assertEquals(B, api.current().value().orElseThrow(), "the API picks up the file it shares in this test");

        // Step 2: the previous token is dropped (empty file): only B works.
        write(previous, "");
        tick();
        assertTrue(iam.matches(B));
        assertFalse(iam.matches(A), "the old token must fail once the previous value is removed");

        // Absent previous file is the same as empty.
        Files.delete(previous);
        tick();
        assertFalse(iam.matches(A));
        assertTrue(iam.matches(B));
        assertTrue(severe().isEmpty(), "a normal rotation logs no error: " + severe());
    }

    @Test
    void notReloadedBeforeTheInterval() throws IOException {
        write(current, A);
        ServiceTokenSource api = api();
        assertEquals(A, api.current().value().orElseThrow());
        write(current, B);
        clock.advance(INTERVAL.minusMillis(1));
        assertEquals(A, api.current().value().orElseThrow());
        clock.advance(Duration.ofMillis(1));
        assertEquals(B, api.current().value().orElseThrow());
    }

    @Test
    void badOrMissingCurrentFileKeepsTheLastGoodTokenAndLogsAnError() throws IOException {
        write(current, A);
        ServiceTokenSource iam = iam();
        assertTrue(iam.matches(A));

        write(current, "too-short");
        tick();
        assertTrue(iam.matches(A), "a too-short file must not replace the last valid token");
        assertFalse(iam.matches("too-short"));
        assertEquals(1, severe().size(), "one error for the bad file");
        assertTrue(severe().get(0).contains("keeping the last valid token"), severe().get(0));

        Files.delete(current);
        tick();
        assertTrue(iam.matches(A), "a missing file must not drop the last valid token");
        assertTrue(iam.isConfigured());
        assertEquals(1, severe().size(), "the error is logged once per failure episode, not every reload");

        write(current, C);
        tick();
        assertTrue(iam.matches(C));
        assertFalse(iam.matches(A));
    }

    @Test
    void tokenValuesNeverAppearInLogs() throws IOException {
        write(current, A);
        ServiceTokenSource iam = iam();
        iam.matches(A);
        write(current, "q7x-invalid");
        write(previous, "w3z-invalid");
        tick();
        iam.matches(B);
        assertFalse(logged.isEmpty());
        for (LogRecord record : logged) {
            assertFalse(record.getMessage().contains(A), record.getMessage());
            assertFalse(record.getMessage().contains("q7x"), "even invalid values stay out of the log");
            assertFalse(record.getMessage().contains("w3z"), "even invalid values stay out of the log");
        }
    }

    @Test
    void missingFileAtStartupKeepsIntrospectionClosed() {
        ServiceTokenSource iam = iam();
        assertFalse(iam.isConfigured());
        assertFalse(iam.matches(A));
        assertFalse(iam.matches(null));
        assertTrue(severe().get(0).contains("introspection stays closed"), severe().toString());
    }

    @Test
    void invalidPreviousFileIsIgnoredAndLogged() throws IOException {
        write(current, B);
        write(previous, "short");
        ServiceTokenSource iam = iam();
        assertTrue(iam.matches(B));
        assertFalse(iam.matches("short"));
        assertEquals(1, severe().size());
    }

    @Test
    void environmentValuesStillWorkForTheOneJvmStack() {
        ServiceTokenSource iam = ServiceTokenSource.create(Map.of(
                SecurityContract.SERVICE_TOKEN_ENV, A,
                SecurityContract.SERVICE_TOKEN_PREVIOUS_ENV, B)::get, true, clock, INTERVAL);
        assertTrue(iam.matches(A));
        assertTrue(iam.matches(B));
        ServiceTokenSource api = ServiceTokenSource.create(Map.of(
                SecurityContract.SERVICE_TOKEN_ENV, A,
                SecurityContract.SERVICE_TOKEN_PREVIOUS_ENV, B)::get, false, clock, INTERVAL);
        assertEquals(A, api.current().value().orElseThrow());
        assertFalse(api.matches(B), "the API never accepts or sends a previous token");
        assertFalse(ServiceTokenSource.fixed(null, A).isConfigured(), "a previous token alone is not a configuration");
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) { this.now = now; }

        void advance(Duration duration) { now = now.plus(duration); }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
