package com.smartcare.api.security;

import com.smartcare.api.CareResource;
import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.push.*;
import com.smartcare.core.audit.AuditEvent;
import com.smartcare.core.audit.AuditUnavailableException;
import com.smartcare.core.security.AuthenticatedIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Full SecurityFilter -> resource -> AuditFilter path, without an IAM server or database. */
class PushAuthorizationTest {
    static class Audit extends AuditTrail {
        final List<AuditEvent> events = new ArrayList<>(); boolean broken;
        @Override public void record(AuditEvent event) { events.add(event); }
        @Override public void require(HttpServletRequest request, AuditEvent event) {
            if (broken) throw new AuditUnavailableException(new IllegalStateException());
            events.add(event); request.setAttribute(RECORDED, event.status());
        }
    }

    @Test void allFourRoutesRequireAuthenticationAndBothWritesRequireTheCallersCsrf() {
        Audit audit = new Audit(); MemorySubscriptions store = new MemorySubscriptions();
        var caller = new ApiDispatcher.Caller("patient", "session-a", "csrf-a");
        var identity = new AuthenticatedIdentity("a", "PATIENT", "csrf-a", Instant.now().plusSeconds(60));
        ApiDispatcher api = new ApiDispatcher(RouteCatalog.discover(CareResource.class), Map.of("session-a", identity), audit,
                new PushResource(PushFixtures.config(), store, audit));
        var none = new ApiAuthorizationMatrix.Call(Map.of(), Map.of("userId", "b"), null);
        var body = new ApiAuthorizationMatrix.Call(Map.of(), Map.of(), PushFixtures.body("https://fcm.googleapis.com/private"));
        var deletion = new ApiAuthorizationMatrix.Call(Map.of("id", "00000000-0000-4000-8000-000000000001"), Map.of(), null);
        for (var route : Map.of("GET push/public-key", none, "GET me/push-subscriptions", none,
                "POST me/push-subscriptions", body, "DELETE me/push-subscriptions/{id}", deletion).entrySet()) {
            assertEquals(401, api.send(route.getKey(), ApiDispatcher.ANONYMOUS, route.getValue()).status());
            assertEquals(401, api.send(route.getKey(), new ApiDispatcher.Caller("expired", "expired", "csrf-a"), route.getValue()).status());
            if (!route.getKey().startsWith("GET")) {
                assertEquals(403, api.send(route.getKey(), caller, route.getValue(), null).status());
                assertEquals(403, api.send(route.getKey(), caller, route.getValue(), "csrf-b").status());
            }
        }
        assertTrue(store.rows.isEmpty());
        assertEquals(200, api.send("GET push/public-key", caller, none).status());
        assertEquals(200, api.send("POST me/push-subscriptions", caller, body).status());
        assertEquals("a", store.rows.values().iterator().next().getString("userId"));
        String id = store.rows.keySet().iterator().next();
        var ownDelete = new ApiAuthorizationMatrix.Call(Map.of("id", id), Map.of(), null);
        audit.broken = true;
        assertEquals(503, api.send("DELETE me/push-subscriptions/{id}", caller, ownDelete).status());
        assertEquals(1, store.rows.size());
        audit.broken = false;
        assertEquals(204, api.send("DELETE me/push-subscriptions/{id}", caller, ownDelete).status());
        assertTrue(store.rows.isEmpty());
        for (var event : audit.events) {
            String json = event.toDocument().toJson();
            for (String secret : List.of("https://fcm.googleapis.com/private", PushFixtures.RECEIVER, PushFixtures.AUTH))
                assertFalse(json.contains(secret));
            assertNull(event.targetPatientId());
        }
    }
}
