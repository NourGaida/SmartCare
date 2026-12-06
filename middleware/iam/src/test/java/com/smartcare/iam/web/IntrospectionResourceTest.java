package com.smartcare.iam.web;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.Roles;
import com.smartcare.core.security.ServiceTokenSource;
import com.smartcare.iam.session.IdentityService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class IntrospectionResourceTest {

    private static final String SECRET = "test-service-token-0123456789abcdef";
    private static final String NEXT = "next-service-token-0123456789abcdef";
    private static final String VALID = "{\"sessionId\":\"valid-session\"}";
    private static final AuthenticatedIdentity IDENTITY =
            new AuthenticatedIdentity("u-1", Roles.PATIENT, "csrf-1", Instant.parse("2026-11-30T18:00:00Z"));

    /** One JVM: loopback mode. */
    private static IntrospectionResource resource(String configuredToken) {
        return resource(ServiceTokenSource.fixed(configuredToken, null), null);
    }

    private static IntrospectionResource resource(ServiceTokenSource tokens, Integer internalPort) {
        IntrospectionResource resource = new IntrospectionResource();
        resource.serviceTokens = tokens;
        resource.internalPort = internalPort;
        resource.identities = new IdentityService() {
            @Override
            public Optional<CurrentIdentity> resolve(String sessionId) {
                return "valid-session".equals(sessionId)
                        ? Optional.of(new CurrentIdentity(IDENTITY, "Patient One"))
                        : Optional.empty();
            }
        };
        return resource;
    }

    private static HttpServletRequest from(String address) {
        return request(address, 8080, Map.of());
    }

    /** A request that arrived on {@code localPort}, from {@code address}, with {@code headers}. */
    private static HttpServletRequest request(String address, int localPort, Map<String, String> headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(IntrospectionResourceTest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getRemoteAddr" -> address;
                    case "getLocalPort" -> localPort;
                    case "getHeader" -> headers.entrySet().stream()
                            .filter(entry -> entry.getKey().equalsIgnoreCase((String) args[0]))
                            .map(Map.Entry::getValue).findFirst().orElse(null);
                    default -> null;
                });
    }

    @Test
    void closedWhenNoServiceTokenIsConfigured() {
        Response response = resource(null).introspect(SECRET, VALID, from("127.0.0.1"));
        assertEquals(503, response.getStatus());
    }

    @Test
    void hiddenFromNonLoopbackCallersEvenWithTheToken() {
        Response response = resource(SECRET).introspect(SECRET, VALID, from("203.0.113.9"));
        assertEquals(404, response.getStatus());
    }

    @Test
    void rejectsWrongOrMissingServiceToken() {
        assertEquals(401, resource(SECRET).introspect("wrong", VALID, from("127.0.0.1")).getStatus());
        assertEquals(401, resource(SECRET).introspect(null, VALID, from("::1")).getStatus());
    }

    @Test
    void returnsActiveIdentityForValidSessionAndInactiveOtherwise() {
        Response active = resource(SECRET).introspect(SECRET, VALID, from("127.0.0.1"));
        assertEquals(200, active.getStatus());
        assertEquals(IDENTITY, IdentityJson.parse((String) active.getEntity()).orElseThrow());

        Response inactive = resource(SECRET).introspect(SECRET, "{\"sessionId\":\"expired\"}", from("127.0.0.1"));
        assertEquals(200, inactive.getStatus());
        assertTrue(IdentityJson.parse((String) inactive.getEntity()).isEmpty());
    }

    @Test
    void theLegacyPathAnswersLikeV1() {
        Response legacy = resource(SECRET).introspectLegacy(SECRET, VALID, from("127.0.0.1"));
        assertEquals(200, legacy.getStatus());
        assertEquals(IDENTITY, IdentityJson.parse((String) legacy.getEntity()).orElseThrow());
        assertEquals(404, resource(SECRET).introspectLegacy(SECRET, VALID, from("203.0.113.9")).getStatus());
        assertEquals(401, resource(SECRET).introspectLegacy("wrong", VALID, from("127.0.0.1")).getStatus());
    }

    @Test
    void rejectsMalformedBodies() {
        for (String body : new String[] {null, "", "[]", "{", "x".repeat(5000)}) {
            assertEquals(400, resource(SECRET).introspect(SECRET, body, from("127.0.0.1")).getStatus(), String.valueOf(body));
        }
    }

    @Test
    void twoJvmsOnlyTheInternalListenerWithoutForwardingHeadersIsServed() {
        IntrospectionResource iam = resource(ServiceTokenSource.fixed(SECRET, null), 8081);
        // The API JVM on the private network: a non-loopback address, on 8081, no forwarding header.
        assertEquals(200, iam.introspect(SECRET, VALID, request("172.20.0.5", 8081, Map.of())).getStatus());
        // The public listener, even from loopback, is never served.
        assertEquals(404, iam.introspect(SECRET, VALID, request("127.0.0.1", 8080, Map.of())).getStatus());
        assertEquals(404, iam.introspect(SECRET, VALID, request("172.20.0.4", 8080, Map.of())).getStatus());
        // On 8081 any forwarding header means the request came through a proxy: refused.
        for (String header : IntrospectionResource.FORWARDING_HEADERS) {
            assertEquals(404, iam.introspect(SECRET, VALID, request("172.20.0.5", 8081, Map.of(header, "x"))).getStatus(), header);
            assertEquals(404, iam.introspect(SECRET, VALID,
                    request("172.20.0.5", 8081, Map.of(header.toLowerCase(), "x"))).getStatus(), header.toLowerCase());
        }
        // Valid caller, wrong token: 401 (the caller check runs first, so outsiders only ever see 404).
        assertEquals(401, iam.introspect("wrong", VALID, request("172.20.0.5", 8081, Map.of())).getStatus());
    }

    @Test
    void anInvalidInternalPortFailsClosed() {
        assertNull(IntrospectionResource.internalPort(null));
        assertNull(IntrospectionResource.internalPort(" "));
        assertEquals(8081, IntrospectionResource.internalPort("8081"));
        for (String bad : new String[] {"abc", "0", "70000", "-1"}) {
            Integer port = IntrospectionResource.internalPort(bad);
            assertEquals(-1, port, bad);
            IntrospectionResource iam = resource(ServiceTokenSource.fixed(SECRET, null), port);
            assertEquals(404, iam.introspect(SECRET, VALID, request("127.0.0.1", 8081, Map.of())).getStatus(), bad);
            assertEquals(404, iam.introspect(SECRET, VALID, request("127.0.0.1", 8080, Map.of())).getStatus(), bad);
        }
    }

    @Test
    void duringARotationTheCurrentAndThePreviousTokenAreAccepted() {
        IntrospectionResource iam = resource(ServiceTokenSource.fixed(NEXT, SECRET), 8081);
        HttpServletRequest api = request("172.20.0.5", 8081, Map.of());
        assertEquals(200, iam.introspect(NEXT, VALID, api).getStatus());
        assertEquals(200, iam.introspect(SECRET, VALID, api).getStatus());
        assertEquals(401, iam.introspect("other-service-token-0123456789abcdef", VALID, api).getStatus());

        IntrospectionResource after = resource(ServiceTokenSource.fixed(NEXT, null), 8081);
        assertEquals(200, after.introspect(NEXT, VALID, api).getStatus());
        assertEquals(401, after.introspect(SECRET, VALID, api).getStatus());
    }

    @Test
    void loopbackDetectionUsesLiteralAddressesOnly() {
        assertTrue(IntrospectionResource.isLoopback("127.0.0.1"));
        assertTrue(IntrospectionResource.isLoopback("::1"));
        assertTrue(IntrospectionResource.isLoopback("0:0:0:0:0:0:0:1"));
        assertFalse(IntrospectionResource.isLoopback("10.0.0.5"));
        assertFalse(IntrospectionResource.isLoopback("localhost"));
        assertFalse(IntrospectionResource.isLoopback(null));
    }
}
