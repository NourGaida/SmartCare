package com.smartcare.iam.web;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.Roles;
import com.smartcare.core.security.ServiceToken;
import com.smartcare.iam.session.IdentityService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class IntrospectionResourceTest {

    private static final String SECRET = "test-service-token-0123456789abcdef";
    private static final AuthenticatedIdentity IDENTITY =
            new AuthenticatedIdentity("u-1", Roles.PATIENT, "csrf-1", Instant.parse("2026-11-30T18:00:00Z"));

    private static IntrospectionResource resource(String configuredToken) {
        IntrospectionResource resource = new IntrospectionResource();
        resource.serviceToken = ServiceToken.of(configuredToken);
        resource.loopbackOnly = true;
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
        return (HttpServletRequest) Proxy.newProxyInstance(IntrospectionResourceTest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, method, args) -> "getRemoteAddr".equals(method.getName()) ? address : null);
    }

    @Test
    void closedWhenNoServiceTokenIsConfigured() {
        Response response = resource(null).introspect(SECRET, "{\"sessionId\":\"valid-session\"}", from("127.0.0.1"));
        assertEquals(503, response.getStatus());
    }

    @Test
    void hiddenFromNonLoopbackCallersEvenWithTheToken() {
        Response response = resource(SECRET).introspect(SECRET, "{\"sessionId\":\"valid-session\"}", from("203.0.113.9"));
        assertEquals(404, response.getStatus());
    }

    @Test
    void rejectsWrongOrMissingServiceToken() {
        assertEquals(401, resource(SECRET).introspect("wrong", "{\"sessionId\":\"valid-session\"}", from("127.0.0.1")).getStatus());
        assertEquals(401, resource(SECRET).introspect(null, "{\"sessionId\":\"valid-session\"}", from("::1")).getStatus());
    }

    @Test
    void returnsActiveIdentityForValidSessionAndInactiveOtherwise() {
        Response active = resource(SECRET).introspect(SECRET, "{\"sessionId\":\"valid-session\"}", from("127.0.0.1"));
        assertEquals(200, active.getStatus());
        assertEquals(IDENTITY, IdentityJson.parse((String) active.getEntity()).orElseThrow());

        Response inactive = resource(SECRET).introspect(SECRET, "{\"sessionId\":\"expired\"}", from("127.0.0.1"));
        assertEquals(200, inactive.getStatus());
        assertTrue(IdentityJson.parse((String) inactive.getEntity()).isEmpty());
    }

    @Test
    void rejectsMalformedBodies() {
        for (String body : new String[] {null, "", "[]", "{", "x".repeat(5000)}) {
            assertEquals(400, resource(SECRET).introspect(SECRET, body, from("127.0.0.1")).getStatus(), String.valueOf(body));
        }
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
