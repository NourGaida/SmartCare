package com.smartcare.api;

import com.mongodb.client.MongoDatabase;
import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.ingestion.IngestionCounters;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.audit.AuditEvent;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.api.persistence.SchemaInitializer;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IngestionHealthSourceTest {

    @Test
    void reportsServiceUnavailableAndOnlyStatusWhenMongoIsUnreachable() {
        MongoProvider provider = new MongoProvider("mongodb://127.0.0.1:1", 2000L);
        try {
            IngestionHealthSource source = new IngestionHealthSource(provider, new SchemaInitializer(provider), traffic());

            long start = System.nanoTime();
            IngestionHealthSource.IngestionHealth health = source.check();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            assertEquals(503, health.status());
            // Public: status and connection state only, no traffic or rejection counters (TASK 04).
            assertEquals("{\"status\":\"error\",\"connected\":false}", health.body());
            assertTrue(elapsedMs < 10_000,
                    "health check waited " + elapsedMs + " ms; it must not use the driver's 30 s default");
        } finally {
            provider.close();
        }
    }

    @Test
    void theCountersAreForAdministratorsOnly() {
        // No database: the one write below fails, and the admin view reports it.
        AuditTrail audit = new AuditTrail((MongoDatabase) null);
        audit.record(AuditEvent.builder(AuditEvent.API, "alerts.read").build(200));
        AdminIngestionResource resource = new AdminIngestionResource(traffic(), audit);

        assertEquals(401, resource.counters(request(null)).getStatus());
        assertEquals(403, resource.counters(request(Roles.PATIENT)).getStatus());
        assertEquals(403, resource.counters(request(Roles.PROFESSIONAL)).getStatus());
        Response admin = resource.counters(request(Roles.ADMIN));
        assertEquals(200, admin.getStatus());
        String body = admin.getEntity().toString();
        assertTrue(body.contains("\"connected\":false"), body);
        assertTrue(body.contains("\"received\":1"), body);
        assertTrue(body.contains("\"rejected\":1"), body);
        assertTrue(body.contains("\"clock_not_synced\":1"), body);
        assertTrue(body.contains("\"lastRejectionReason\":\"clock_not_synced\""), body);
        assertTrue(body.contains("\"auditWriteFailures\":1"), body);
        for (String counter : new String[] {"push_sent", "push_expired", "push_failed", "push_dropped"}) {
            assertTrue(body.contains("\"" + counter + "\":0"), body);
        }
        assertEquals("no-store", admin.getHeaderString("Cache-Control"));
    }

    private static IngestionCounters traffic() {
        IngestionCounters counters = new IngestionCounters();
        counters.setConnected(false);
        counters.messageReceived();
        counters.rejected("clock_not_synced");
        return counters;
    }

    private static HttpServletRequest request(String role) {
        AuthenticatedIdentity identity = role == null ? null
                : new AuthenticatedIdentity("user-1", role, "csrf", Instant.now().plusSeconds(60));
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getAttribute") && SecurityFilter.IDENTITY_ATTR.equals(args[0])) return identity;
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
