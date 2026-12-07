package com.smartcare.api.push;

import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.persistence.AlertRepository;
import com.smartcare.api.persistence.CareRepository;
import com.smartcare.core.audit.AuditEvent;
import jakarta.enterprise.concurrent.ManagedExecutorService;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PushServiceTest {
    private static final String ALERT = "f18d8b32-5c0c-4ef8-8d23-32bbf26f9217";
    static class Alerts extends AlertRepository {
        String source = "rule-detector";
        @Override public Optional<Document> findById(String id) {
            return Optional.of(new Document("patientId", "patient").append("source", source));
        }
    }
    static class Care extends CareRepository {
        boolean patientActive = true, professionalActive = true, assigned = true;
        int lookups;
        @Override public Set<String> pushRecipients(String patientId) {
            lookups++;
            if (!patientActive) return Set.of();
            return professionalActive && assigned ? Set.of("patient", "professional") : Set.of("patient");
        }
    }
    static class Audit extends AuditTrail {
        final List<AuditEvent> events = new ArrayList<>();
        @Override public void require(AuditEvent event) { events.add(event); }
    }
    record Sent(java.net.URI endpoint, Map<String, String> headers, byte[] body) {}
    final PushCounters counters = new PushCounters();
    final MemorySubscriptions store = new MemorySubscriptions();
    final Care care = new Care();
    final Alerts alerts = new Alerts();
    final Audit audit = new Audit();
    final List<Sent> sent = new ArrayList<>();
    final List<Duration> delays = new ArrayList<>();
    final Deque<PushTransport.Result> responses = new ArrayDeque<>();
    final Instant now = Instant.parse("2026-12-07T10:00:00Z");
    Runnable onSend = () -> {};
    final PushService service = new PushService(PushFixtures.config(), alerts, care, store,
            (uri, headers, body) -> {
                sent.add(new Sent(uri, headers, body)); onSend.run();
                return responses.isEmpty() ? new PushTransport.Result(201, null) : responses.removeFirst();
            }, counters, audit, Clock.fixed(now, ZoneOffset.UTC), delays::add);

    String add(String user) {
        return store.subscribe(user, "https://fcm.googleapis.com/" + UUID.randomUUID(), PushFixtures.RECEIVER, PushFixtures.AUTH,
                "browser", ignored -> {}).id();
    }

    @Test void exactPayloadHeadersOneDeliveryPerEligibleSubscriptionAndSuccessMetadata() throws Exception {
        String patient = add("patient"), professional = add("professional"); add("unassigned"); add("admin");
        service.dispatch(ALERT);
        assertEquals(2, sent.size());
        assertEquals(Set.of(patient, professional), store.successful);
        assertEquals(2, counters.snapshot().sent());
        for (Sent request : sent) {
            assertArrayEquals(("{\"alertId\":\"" + ALERT + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    WebPushCryptoTest.decrypt(request.body()));
            assertEquals("3600", request.headers().get("TTL")); assertEquals("high", request.headers().get("Urgency"));
            assertEquals("aes128gcm", request.headers().get("Content-Encoding"));
            assertTrue(request.headers().get("Topic").matches("[A-Za-z0-9_-]{1,32}"));
            assertFalse(request.headers().toString().contains("patient"));
        }
        assertFalse(Arrays.equals(sent.get(0).body(), sent.get(1).body()), "fresh ECDH key and salt for every delivery");
        assertTrue(delays.isEmpty());
    }

    @Test void unassignmentAndInactiveAccountsBeforeDispatchExcludeRecipients() throws Exception {
        add("patient"); add("professional");
        assertTrue(service.offer(ALERT)); care.assigned = false;
        service.dispatch(ALERT); assertEquals(1, sent.size());
        sent.clear(); care.assigned = true; care.professionalActive = false;
        service.dispatch(ALERT); assertEquals(1, sent.size());
        sent.clear(); care.patientActive = false;
        service.dispatch(ALERT); assertTrue(sent.isEmpty());
    }

    @Test void unsubscribeAndReassignmentBeforeDispatchUseCurrentStorage() throws Exception {
        String id = add("professional");
        service.offer(ALERT);
        store.subscribe("unassigned", store.rows.get(id).getString("endpoint"), PushFixtures.RECEIVER, PushFixtures.AUTH, "", ignored -> {});
        service.dispatch(ALERT); assertTrue(sent.isEmpty());
        String patient = add("patient");
        store.unsubscribe("patient", patient, ignored -> {});
        service.dispatch(ALERT); assertTrue(sent.isEmpty());
    }

    @Test void retryAfterSecondsAndDateAreHonoredAndTotalAttemptsAreThree() throws Exception {
        add("patient");
        responses.add(new PushTransport.Result(429, "12"));
        responses.add(new PushTransport.Result(503, DateTimeFormatter.RFC_1123_DATE_TIME.format(now.plusSeconds(30).atZone(ZoneOffset.UTC))));
        responses.add(new PushTransport.Result(201, null));
        service.dispatch(ALERT);
        assertEquals(3, sent.size()); assertEquals(List.of(Duration.ofSeconds(12), Duration.ofSeconds(30)), delays);
        assertEquals(1, counters.snapshot().sent()); assertEquals(0, counters.snapshot().failed());
    }

    @Test void transientFailuresExhaustAndPermanentResponsesNeverRetryOrFollowRedirects() throws Exception {
        add("patient");
        for (int status : List.of(429, 500, 599, 400, 401, 403, 200, 202, 301, 307)) {
            sent.clear(); delays.clear(); responses.clear();
            for (int n = 0; n < 3; n++) responses.add(new PushTransport.Result(status, null));
            service.dispatch(ALERT);
            int attempts = status == 429 || status >= 500 ? 3 : 1;
            assertEquals(attempts, sent.size(), "status " + status);
            assertEquals(attempts == 3 ? List.of(Duration.ofSeconds(1), Duration.ofSeconds(2)) : List.of(), delays);
        }
        assertEquals(10, counters.snapshot().failed()); assertEquals(0, counters.snapshot().sent());
    }

    @Test void goneAndNotFoundRemoveExpiredSubscriptionsWithPrivateWriteAheadAudit() throws Exception {
        for (int status : List.of(404, 410)) {
            String id = add("patient"); responses.add(new PushTransport.Result(status, null));
            service.dispatch(ALERT);
            assertTrue(store.find(id).isEmpty());
        }
        assertEquals(2, counters.snapshot().expired()); assertEquals(0, counters.snapshot().failed());
        assertEquals(2, audit.events.size());
        for (var event : audit.events) {
            assertEquals("push.unsubscribe", event.action());
            assertFalse(event.toDocument().toJson().contains("https://"));
            assertFalse(event.toDocument().toJson().contains(PushFixtures.AUTH));
        }
    }

    @Test void revokedEligibilityBeforeRetryPreventsSendingAgain() throws Exception {
        add("professional"); responses.add(new PushTransport.Result(503, null));
        onSend = () -> care.assigned = false;
        service.dispatch(ALERT); assertEquals(1, sent.size());
        assertEquals(0, counters.snapshot().failed());
    }

    @Test void transferredSubscriptionBeforeRetryMustNotReceiveThePreviousUsersAlert() throws Exception {
        String id = add("patient"); responses.add(new PushTransport.Result(503, null));
        onSend = () -> store.subscribe("professional", store.rows.get(id).getString("endpoint"),
                PushFixtures.RECEIVER, PushFixtures.AUTH, "", ignored -> {});
        service.dispatch(ALERT); assertEquals(1, sent.size());
    }

    @Test void noInfiniteRetryAfterOrUnboundedNetworkRetries() throws Exception {
        add("patient"); responses.add(new PushTransport.Result(429, "7200"));
        service.dispatch(ALERT); assertEquals(1, sent.size()); assertTrue(delays.isEmpty()); assertEquals(1, counters.snapshot().failed());
        AtomicInteger attempts = new AtomicInteger();
        var failing = new PushService(PushFixtures.config(), alerts, care, store,
                (uri, headers, body) -> { attempts.incrementAndGet(); throw new IOException("must never be logged: endpoint"); },
                counters, audit, Clock.fixed(now, ZoneOffset.UTC), delays::add);
        failing.dispatch(ALERT); assertEquals(3, attempts.get()); assertEquals(2, counters.snapshot().failed());
        assertEquals(Duration.ofSeconds(2), PushService.retryDelay("malformed", Duration.ofSeconds(2), now));
        assertEquals(Duration.ofSeconds(Long.MAX_VALUE), PushService.retryDelay("999999999999999999999999", Duration.ofSeconds(2), now));
    }

    @Test void overflowOffersAreBoundedNonblockingAndNeverQueryRecipientsOrPerformHttp() {
        for (int n = 0; n < 1000; n++) assertTrue(service.offer(ALERT));
        assertTimeoutPreemptively(Duration.ofMillis(500), () -> assertFalse(service.offer(ALERT)));
        assertEquals(1000, service.queued()); assertEquals(1, counters.snapshot().dropped()); assertTrue(sent.isEmpty());
        assertEquals(0, care.lookups, "offers must never query recipients on the callback thread");
        var disabled = new PushService(new PushConfig(Map.of()), null, null, null, null, counters, null);
        assertFalse(disabled.offer(ALERT)); assertEquals(0, disabled.queued()); assertEquals(1, counters.snapshot().dropped());
    }

    @Test void onlyOneManagedWorkerStartsAndTheContainerExecutorIsNeverShutDown() {
        AtomicInteger submits = new AtomicInteger(); CompletableFuture<Void> task = new CompletableFuture<>();
        service.executor = (ManagedExecutorService) Proxy.newProxyInstance(ManagedExecutorService.class.getClassLoader(),
                new Class<?>[] {ManagedExecutorService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("submit")) { submits.incrementAndGet(); return task; }
                    throw new AssertionError("unexpected executor operation " + method.getName());
                });
        service.start(new Object()); service.start(new Object()); assertEquals(1, submits.get());
        service.stop(); assertTrue(task.isCancelled()); assertFalse(service.offer(ALERT));
        var disabled = new PushService(new PushConfig(Map.of()), null, null, null, null, counters, null);
        disabled.start(new Object()); disabled.stop(); // no executor exists, and none is needed
    }

    @Test void shadowPredictionsCannotBeDispatchedEvenIfAnIdWereAccidentallyQueued() throws Exception {
        add("patient"); alerts.source = "ml";
        service.dispatch(ALERT); assertTrue(sent.isEmpty());
    }
}
