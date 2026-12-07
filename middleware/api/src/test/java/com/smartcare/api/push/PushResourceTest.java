package com.smartcare.api.push;

import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.audit.AuditEvent;
import com.smartcare.core.audit.AuditUnavailableException;
import com.smartcare.core.security.AuthenticatedIdentity;
import jakarta.json.Json;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PushResourceTest {
    static class RecordingAudit extends AuditTrail {
        final List<AuditEvent> events = new ArrayList<>();
        boolean unavailable;
        @Override public void require(HttpServletRequest request, AuditEvent event) {
            if (unavailable) throw new AuditUnavailableException(new IllegalStateException());
            events.add(event); request.setAttribute(RECORDED, event.status());
        }
    }
    static HttpServletRequest request(String userId) {
        Map<String, Object> attributes = new HashMap<>();
        if (userId != null) attributes.put(SecurityFilter.IDENTITY_ATTR,
                new AuthenticatedIdentity(userId, "PATIENT", "csrf", Instant.now().plusSeconds(60)));
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(), new Class<?>[] {HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAttribute" -> attributes.get(args[0]);
                    case "setAttribute" -> { attributes.put((String) args[0], args[1]); yield null; }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
    private static String id(Response response) {
        assertEquals(200, response.getStatus(), String.valueOf(response.getEntity()));
        return Json.createReader(new StringReader(response.getEntity().toString())).readObject().getString("id");
    }

    @Test void disabledRoutesAre404WithoutTouchingStorageAndStillRequireIdentity() {
        for (String missing : List.of("VAPID_PUBLIC_KEY", "VAPID_PRIVATE_KEY")) {
            Map<String, String> environment = new HashMap<>(PushFixtures.environment()); environment.remove(missing);
            PushResource resource = new PushResource(new PushConfig(environment), null, null);
            assertEquals(404, resource.publicKey(request("a")).getStatus());
            assertEquals(404, resource.list(request("a")).getStatus());
            assertEquals(404, resource.subscribe(request("a"), "agent", "invalid").getStatus());
            assertEquals(404, resource.unsubscribe(request("a"), "id").getStatus());
            assertEquals(401, resource.publicKey(request(null)).getStatus());
            assertEquals(401, resource.list(request(null)).getStatus());
            assertEquals(401, resource.subscribe(request(null), null, "").getStatus());
            assertEquals(401, resource.unsubscribe(request(null), "id").getStatus());
        }
    }

    @Test void sessionOwnsRegistrationReassignmentListingAndDeletionAndAuditContainsOnlyId() {
        var store = new MemorySubscriptions(); var audit = new RecordingAudit();
        PushResource resource = new PushResource(PushFixtures.config(), store, audit);
        String endpoint = "https://fcm.googleapis.com/private-token";
        String id = id(resource.subscribe(request("a"), "browser\r\n" + "x".repeat(200), PushFixtures.body(endpoint)));
        assertEquals("a", store.find(id).orElseThrow().userId());
        assertEquals(160, store.rows.get(id).getString("userAgent").length());
        assertEquals(id, id(resource.subscribe(request("b"), "new browser", PushFixtures.body(endpoint))));
        assertEquals("b", store.find(id).orElseThrow().userId());
        assertTrue(store.list("a").isEmpty());
        assertEquals(404, resource.unsubscribe(request("a"), id).getStatus());
        assertEquals(1, store.rows.size());
        String listed = resource.list(request("b")).getEntity().toString();
        assertTrue(listed.contains(id));
        for (String secret : List.of(endpoint, PushFixtures.RECEIVER, PushFixtures.AUTH, "userId", "p256dh", "auth", "endpoint"))
            assertFalse(listed.contains(secret), secret);
        assertEquals(204, resource.unsubscribe(request("b"), id).getStatus());
        assertTrue(store.rows.isEmpty());
        assertEquals(List.of("push.subscribe", "push.subscribe", "push.unsubscribe"), audit.events.stream().map(AuditEvent::action).toList());
        for (var event : audit.events) {
            assertEquals(id, event.targetId()); assertNull(event.targetPatientId());
            for (String secret : List.of(endpoint, PushFixtures.RECEIVER, PushFixtures.AUTH, "private-token"))
                assertFalse(event.toDocument().toJson().contains(secret));
        }
    }

    @Test void capAppliesToNewEndpointsAndReassignmentWithoutEvictingPreviousOwner() {
        var store = new MemorySubscriptions(); var audit = new RecordingAudit();
        PushResource resource = new PushResource(PushFixtures.config(), store, audit);
        for (int n = 0; n < 10; n++) id(resource.subscribe(request("a"), "browser", PushFixtures.body("https://fcm.googleapis.com/a" + n)));
        String other = id(resource.subscribe(request("b"), "browser", PushFixtures.body("https://fcm.googleapis.com/other")));
        int audited = audit.events.size();
        assertEquals(409, resource.subscribe(request("a"), "browser", PushFixtures.body("https://fcm.googleapis.com/overflow")).getStatus());
        assertEquals(409, resource.subscribe(request("a"), "browser", PushFixtures.body("https://fcm.googleapis.com/other")).getStatus());
        assertEquals("b", store.find(other).orElseThrow().userId());
        assertEquals(audited, audit.events.size(), "no write-ahead event for a rejected mutation");
        id(resource.subscribe(request("a"), "updated browser", PushFixtures.body("https://fcm.googleapis.com/a0")));
        assertEquals(10, store.list("a").size(), "updating an existing subscription must work at capacity");
    }

    @Test void concurrentRegistrationsCannotExceedTheCap() throws Exception {
        var store = new MemorySubscriptions();
        // Two concurrent HTTP requests both execute the production synchronized cap/mutation method.
        var failures = new java.util.concurrent.atomic.AtomicInteger();
        for (int n = 0; n < 9; n++) store.subscribe("a", "e" + n, "k", "a", "", ignored -> {});
        var gate = new java.util.concurrent.CountDownLatch(1);
        Runnable register = () -> {
            try { gate.await(); store.subscribe("a", UUID.randomUUID().toString(), "k", "a", "", ignored -> {}); }
            catch (PushSubscriptionRepository.LimitException expected) { failures.incrementAndGet(); }
            catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        };
        Thread first = Thread.ofPlatform().unstarted(register), second = Thread.ofPlatform().unstarted(register);
        first.start(); second.start(); gate.countDown(); first.join(); second.join();
        assertEquals(10, store.list("a").size()); assertEquals(1, failures.get());
    }

    @Test void auditFailureLeavesAllMutationsUntouchedAndInvalidInputIsPrivate() {
        var store = new MemorySubscriptions(); var audit = new RecordingAudit();
        PushResource resource = new PushResource(PushFixtures.config(), store, audit);
        String endpoint = "https://fcm.googleapis.com/private-token";
        String id = id(resource.subscribe(request("a"), "browser", PushFixtures.body(endpoint)));
        audit.unavailable = true;
        assertEquals(503, resource.subscribe(request("b"), "browser", PushFixtures.body(endpoint)).getStatus());
        assertEquals("a", store.find(id).orElseThrow().userId());
        assertEquals(503, resource.unsubscribe(request("a"), id).getStatus()); assertEquals(1, store.rows.size());
        for (String body : List.of("{}", "not-json", PushFixtures.body("https://127.0.0.1/private-token"),
                PushFixtures.body(endpoint).replace(PushFixtures.RECEIVER, "invalid"),
                PushFixtures.body(endpoint).replace(PushFixtures.AUTH, "invalid"))) {
            Response result = resource.subscribe(request("a"), "browser", body);
            assertEquals(400, result.getStatus()); assertFalse(result.getEntity().toString().contains("private-token"));
        }
    }
}
