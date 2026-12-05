package com.smartcare.api.security;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.Roles;
import com.smartcare.core.security.ServiceToken;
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
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

// Exercises the real HTTP client against a loopback stand-in for IAM's introspection endpoint.
class IamIntrospectionClientTest {

    private static final String SECRET = "integration-test-service-token-0001";
    private static final AuthenticatedIdentity PRO =
            new AuthenticatedIdentity("pro-1", Roles.PROFESSIONAL, "csrf-pro", Instant.parse("2026-11-30T18:00:00Z"));

    private HttpServer server;
    private final AtomicReference<String> lastToken = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastRequestId = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply = IdentityJson.active(PRO);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/iam/api/internal/sessions/introspect", exchange -> {
            lastToken.set(exchange.getRequestHeaders().getFirst("X-SmartCare-Service-Token"));
            lastRequestId.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private IamIntrospectionClient client(String token) {
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/iam/api");
        return new IamIntrospectionClient(base, ServiceToken.of(token), Duration.ofSeconds(2));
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
    void defaultBaseTargetsTheLocalWildFlyListener() {
        assertEquals("http://127.0.0.1:8080/iam/api/internal/sessions/introspect",
                new IamIntrospectionClient(URI.create("http://127.0.0.1:8080/iam/api/"), ServiceToken.of(SECRET),
                        Duration.ofSeconds(1)).endpoint().toString());
    }
}
