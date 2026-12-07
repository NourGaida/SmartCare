package com.smartcare.api.push;

import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.persistence.AlertRepository;
import com.smartcare.api.persistence.CareRepository;
import com.smartcare.core.audit.AuditEvent;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import jakarta.enterprise.concurrent.ManagedExecutorService;
import jakarta.enterprise.concurrent.ManagedExecutors;
import jakarta.enterprise.concurrent.ManagedTask;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/** One managed consumer; only opaque alert IDs cross the bounded, volatile queue. */
@ApplicationScoped
public class PushService implements AlertPushQueue {
    static final int CAPACITY = 1000;
    private final BlockingQueue<String> queue = new ArrayBlockingQueue<>(CAPACITY);
    private final PushConfig config;
    private final AlertRepository alerts;
    private final CareRepository care;
    private final PushSubscriptionRepository subscriptions;
    private final PushTransport transport;
    private final PushCounters counters;
    private final AuditTrail audit;
    private final Clock clock;
    private final Sleeper sleeper;
    @Resource(lookup = "java:comp/DefaultManagedExecutorService")
    ManagedExecutorService executor;
    private volatile boolean stopping;
    private Future<?> worker;

    protected PushService() { this(null, null, null, null, null, null, null); }
    @Inject public PushService(PushConfig config, AlertRepository alerts, CareRepository care,
                               PushSubscriptionRepository subscriptions, PushTransport transport,
                               PushCounters counters, AuditTrail audit) {
        this(config, alerts, care, subscriptions, transport, counters, audit, Clock.systemUTC(),
                duration -> TimeUnit.NANOSECONDS.sleep(duration.toNanos()));
    }
    PushService(PushConfig config, AlertRepository alerts, CareRepository care, PushSubscriptionRepository subscriptions,
                PushTransport transport, PushCounters counters, AuditTrail audit, Clock clock, Sleeper sleeper) {
        this.config = config; this.alerts = alerts; this.care = care; this.subscriptions = subscriptions;
        this.transport = transport; this.counters = counters; this.audit = audit; this.clock = clock; this.sleeper = sleeper;
    }
    @FunctionalInterface interface Sleeper { void sleep(Duration duration) throws InterruptedException; }

    @Override public boolean offer(String alertId) {
        if (!config.enabled()) return false;
        if (stopping || !queue.offer(alertId)) { counters.dropped(); return false; }
        return true;
    }

    public synchronized void start(@Observes @Initialized(ApplicationScoped.class) Object event) {
        if (config.enabled() && worker == null && !stopping) worker = executor.submit(
                ManagedExecutors.managedTask(this::consume, Map.of(ManagedTask.LONGRUNNING_HINT, "true"), null));
    }
    private void consume() {
        while (!stopping && !Thread.currentThread().isInterrupted()) {
            try {
                String id = queue.poll(1, TimeUnit.SECONDS);
                if (id != null) dispatch(id);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException failure) {
                // Never log exception messages: an HTTP/Mongo exception can contain an endpoint.
                counters.failed();
            }
        }
    }
    @PreDestroy public synchronized void stop() {
        stopping = true;
        if (worker != null) worker.cancel(true);
        queue.clear();
        // The container owns the executor; never shut it down here.
    }
    int queued() { return queue.size(); }

    void dispatch(String id) throws InterruptedException {
        if (!config.enabled()) return;
        var alert = alerts.findById(id).orElse(null);
        if (alert == null || !"rule-detector".equals(alert.getString("source"))) return;
        UUID event = UUID.fromString(id);
        String patientId = alert.getString("patientId");
        Set<String> recipients = care.pushRecipients(patientId);
        byte[] payload = ("{\"alertId\":\"" + event + "\"}").getBytes(StandardCharsets.UTF_8);
        Instant deadline = clock.instant().plusSeconds(3600);
        for (var row : subscriptions.forUsers(recipients)) {
            if (stopping) return;
            deliver(row, patientId, payload, event.toString().replace("-", ""), deadline);
        }
    }

    private void deliver(PushSubscriptionRepository.Subscription original, String patientId, byte[] payload,
                         String topic, Instant deadline) throws InterruptedException {
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (stopping) return;
            if (!clock.instant().isBefore(deadline)) { counters.failed(); return; }
            // Reassignment, unsubscribe, unassignment and account deactivation take effect before every attempt.
            var row = subscriptions.find(original.id()).orElse(null);
            if (row == null || !row.userId().equals(original.userId()) || !care.pushRecipients(patientId).contains(row.userId())) return;
            Duration delay = Duration.ofSeconds(1L << (attempt - 1));
            try {
                var endpoint = config.endpoint(row.endpoint());
                byte[] encrypted = WebPushCrypto.encrypt(payload, row.p256dh(), row.auth());
                var result = transport.send(endpoint, Map.of(
                        "Authorization", WebPushCrypto.authorization(config, endpoint, clock.instant()),
                        "Content-Encoding", "aes128gcm", "Content-Type", "application/octet-stream",
                        "TTL", "3600", "Urgency", "high", "Topic", topic), encrypted);
                if (result.status() == 201) {
                    counters.sent();
                    subscriptions.succeeded(row);
                    return;
                }
                if (result.status() == 404 || result.status() == 410) {
                    if (subscriptions.expired(row, id -> audit.require(AuditEvent.builder(AuditEvent.API, "push.unsubscribe")
                            .target("push-subscription", id, null).build(204)))) counters.expired();
                    return;
                }
                if (result.status() != 429 && (result.status() < 500 || result.status() > 599)) {
                    counters.failed(); return;
                }
                delay = retryDelay(result.retryAfter(), delay, clock.instant());
            } catch (IOException transientFailure) {
                // Bounded retry, without exposing an endpoint through exception logging.
            } catch (InterruptedException interrupted) {
                counters.failed();
                throw interrupted;
            } catch (Exception terminalFailure) {
                counters.failed(); return;
            }
            if (attempt == 3 || delay.compareTo(Duration.between(clock.instant(), deadline)) >= 0) {
                counters.failed(); return;
            }
            sleeper.sleep(delay);
        }
    }

    static Duration retryDelay(String retryAfter, Duration backoff, Instant now) {
        if (retryAfter == null) return backoff;
        try {
            String value = retryAfter.strip();
            Duration requested;
            if (value.matches("[0-9]+")) {
                try { requested = Duration.ofSeconds(Long.parseLong(value)); }
                catch (NumberFormatException tooLong) { requested = Duration.ofSeconds(Long.MAX_VALUE); }
            } else {
                requested = Duration.between(now, ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            }
            return requested.compareTo(backoff) > 0 ? requested : backoff;
        } catch (RuntimeException invalid) { return backoff; }
    }
}
