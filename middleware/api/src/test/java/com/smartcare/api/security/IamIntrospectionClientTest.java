package com.smartcare.api.security;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.Roles;
import com.smartcare.core.security.ServiceTokenSource;
import com.smartcare.core.web.RequestContext;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

// Exercises the real HTTP client against a loopback stand-in for IAM's introspection endpoint.
class IamIntrospectionClientTest {

    private static final String SECRET = "integration-test-service-token-0001";
    private static final Instant NOW = Instant.parse("2026-12-06T12:00:00Z");
    private static final AuthenticatedIdentity PRO =
            new AuthenticatedIdentity("pro-1", Roles.PROFESSIONAL, "csrf-pro", NOW.plus(Duration.ofHours(8)));

    private HttpServer server;
    private final AtomicReference<String> lastToken = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastRequestId = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile int status = 200;
    private volatile String reply = IdentityJson.active(PRO);
    private volatile long delayMillis;
    private final MutableClock clock = new MutableClock(NOW);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/iam/api/internal/v1/sessions/introspect", exchange -> {
            calls.incrementAndGet();
            lastToken.set(exchange.getRequestHeaders().getFirst("X-SmartCare-Service-Token"));
            lastRequestId.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private URI base() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/iam/api");
    }

    private IamIntrospectionClient client(String token) {
        return new IamIntrospectionClient(base(), ServiceTokenSource.fixed(token, null), Duration.ofSeconds(2));
    }

    private IamIntrospectionClient cached(Duration ttl) {
        return new IamIntrospectionClient(base(), ServiceTokenSource.fixed(SECRET, null), Duration.ofSeconds(2),
                new IntrospectionCache(ttl, clock));
    }

    @Test
    void sendsSessionAndServiceTokenAndParsesTheIdentity() {
        var result = client(SECRET).verify("cookie-value");
        assertEquals(IdentityVerifier.Status.AUTHENTICATED, result.status());
        assertEquals(PRO, result.identity());
        assertEquals(SECRET, lastToken.get());
        assertEquals("{\"sessionId\":\"cookie-value\"}", lastBody.get());
    }

    @Test
    void forwardsTheRequestIdOfTheCallerSoIamLogsTheSameId() {
        try (RequestContext.Scope scope = RequestContext.open("0f8fad5b-d9cb-469f-a165-70867728950e", null)) {
            client(SECRET).verify("cookie-value");
        }
        assertEquals("0f8fad5b-d9cb-469f-a165-70867728950e", lastRequestId.get());

        client(SECRET).verify("cookie-value");
        assertNull(lastRequestId.get(), "no request, no request ID");
    }

    @Test
    void inactiveAnswerMeansUnauthenticated() {
        reply = IdentityJson.inactive();
        assertEquals(IdentityVerifier.Status.UNAUTHENTICATED, client(SECRET).verify("old").status());
    }

    @Test
    void iamErrorsAndOutagesFailClosed() {
        status = 503;
        assertEquals(IdentityVerifier.Status.UNAVAILABLE, client(SECRET).verify("cookie").status());
        status = 401;
        assertEquals(IdentityVerifier.Status.UNAVAILABLE, client(SECRET).verify("cookie").status());
        server.stop(0);
        assertEquals(IdentityVerifier.Status.UNAVAILABLE, client(SECRET).verify("cookie").status());
    }

    @Test
    void aSlowIamTimesOutAfterOneSecondAndFailsClosed() {
        assertEquals(1_000, IamIntrospectionClient.TIMEOUT_MILLIS, "the production timeout (D10)");
        IamIntrospectionClient client = new IamIntrospectionClient(base(), ServiceTokenSource.fixed(SECRET, null),
                Duration.ofMillis(IamIntrospectionClient.TIMEOUT_MILLIS));
        assertEquals(IdentityVerifier.Status.AUTHENTICATED, client.verify("warm-up").status(), "warm-up call");
        delayMillis = 2_500;
        long started = System.nanoTime();
        assertEquals(IdentityVerifier.Status.UNAVAILABLE, client.verify("cookie").status());
        long tookMillis = (System.nanoTime() - started) / 1_000_000;
        assertTrue(tookMillis >= 900 && tookMillis < 2_000, "gave up after " + tookMillis + " ms");
    }

    @Test
    void missingServiceTokenNeverCallsIam() {
        assertEquals(IdentityVerifier.Status.UNAVAILABLE, client("too-short").verify("cookie").status());
        assertNull(lastBody.get());
    }

    @Test
    void blankOrOversizedCookiesAreRejectedLocally() {
        assertEquals(IdentityVerifier.Status.UNAUTHENTICATED, client(SECRET).verify(" ").status());
        assertEquals(IdentityVerifier.Status.UNAUTHENTICATED, client(SECRET).verify("x".repeat(600)).status());
        assertNull(lastBody.get());
    }

    @Test
    void targetsTheV1PathOfTheConfiguredBase() {
        assertEquals("http://127.0.0.1:8080/iam/api/internal/v1/sessions/introspect",
                new IamIntrospectionClient(URI.create("http://127.0.0.1:8080/iam/api/"), ServiceTokenSource.fixed(SECRET, null),
                        Duration.ofSeconds(1)).endpoint().toString());
        assertEquals("http://wildfly-iam:8081/iam/api/internal/v1/sessions/introspect",
                new IamIntrospectionClient(URI.create("http://wildfly-iam:8081/iam/api"), ServiceTokenSource.fixed(SECRET, null),
                        Duration.ofSeconds(1)).endpoint().toString());
    }

    // ---- Cache OFF (the default) and ON (D10) ----

    @Test
    void cacheOffEveryRequestAsksIamSoALogoutTakesEffectAtOnce() {
        IamIntrospectionClient client = cached(Duration.ZERO);
        assertEquals(IdentityVerifier.Status.AUTHENTICATED, client.verify("cookie").status());
        assertEquals(IdentityVerifier.Status.AUTHENTICATED, client.verify("cookie").status());
        assertEquals(2, calls.get(), "TTL 0: no answer is stored");
        reply = IdentityJson.inactive(); // logout in IAM
        assertEquals(IdentityVerifier.Status.UNAUTHENTICATED, client.verify("cookie").status());
    }

    @Test
    void cacheOnServesAnActiveSessionWithoutAskingIamAgain() {
        IamIntrospectionClient client = cached(Duration.ofSeconds(15));
        assertEquals(PRO, client.verify("cookie").identity());
        assertEquals(PRO, client.verify("cookie").identity());
        assertEquals(1, calls.get());
        assertEquals(IdentityVerifier.Status.AUTHENTICATED, client.verify("other-cookie").status());
        assertEquals(2, calls.get(), "another session is checked with IAM");
    }

    @Test
    void cacheOnARevokedSessionIsNeverServedPastTheTtl() {
        IamIntrospectionClient client = cached(Duration.ofSeconds(15));
        assertEquals(IdentityVerifier.Status.AUTHENTICATED, client.verify("cookie").status());
        reply = IdentityJson.inactive(); // logout in IAM
        clock.advance(Duration.ofSeconds(15));
        assertEquals(IdentityVerifier.Status.UNAUTHENTICATED, client.verify("cookie").status());
        assertEquals(2, calls.get());
        assertEquals(IdentityVerifier.Status.UNAUTHENTICATED, client.verify("cookie").status(),
                "once IAM has said inactive, the session is never served from the cache");
        assertEquals(3, calls.get(), "refusals are not cached either");
    }

    @Test
    void cacheOnAnExpiredSessionIsNeverServed() {
        AuthenticatedIdentity shortLived = new AuthenticatedIdentity("pro-1", Roles.PROFESSIONAL, "csrf-pro",
                NOW.plus(Duration.ofSeconds(5)));
        reply = IdentityJson.active(shortLived);
        IamIntrospectionClient client = cached(Duration.ofSeconds(60));
        assertEquals(IdentityVerifier.Status.AUTHENTICATED, client.verify("cookie").status());
        clock.advance(Duration.ofSeconds(5));
        reply = IdentityJson.inactive();
        assertEquals(IdentityVerifier.Status.UNAUTHENTICATED, client.verify("cookie").status(),
                "the entry ends at the session's expiresAt, not at the TTL");

        reply = IdentityJson.active(new AuthenticatedIdentity("pro-1", Roles.PROFESSIONAL, "csrf-pro", NOW));
        client.verify("already-expired");
        int before = calls.get();
        client.verify("already-expired");
        assertEquals(before + 1, calls.get(), "an answer that is already past expiresAt is never stored");
    }

    @Test
    void cacheOnAnIamOutageIsNeverAnsweredFromTheCache() {
        IamIntrospectionClient client = cached(Duration.ofSeconds(15));
        assertEquals(IdentityVerifier.Status.AUTHENTICATED, client.verify("cookie").status());
        status = 503;
        assertEquals(IdentityVerifier.Status.UNAVAILABLE, client.verify("another-cookie").status());
        assertEquals(IdentityVerifier.Status.UNAVAILABLE, client.verify("cookie").status(),
                "after IAM failed once, the cached session is not served: the request goes to IAM and gets 503");
        server.stop(0);
        assertEquals(IdentityVerifier.Status.UNAVAILABLE, client.verify("cookie").status());
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) { this.now = now; }

        void advance(Duration duration) { now = now.plus(duration); }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
