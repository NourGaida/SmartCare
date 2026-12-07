package com.smartcare.api.ingestion;

import com.smartcare.api.persistence.Measurement;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Direct MQTT ingestion (replaces the Node-RED gateway). Subscribes to the raw device topic,
 * validates and persists each measurement, publishes a minimised rejection event for invalid
 * input and notifies the rule detector only after a successful, in-order MongoDB write.
 * Lives in the API WAR only, so exactly one receiver runs per WildFly server.
 */
@ApplicationScoped
public class MqttReceiver {

    static final long DEFAULT_RECONNECT_DELAY_MS = 5_000L;
    private static final long CONNECT_TIMEOUT_MS = 10_000L;
    private static final int MAX_PREDICTION_ATTEMPTS = 3;
    private static final Logger LOG = Logger.getLogger(MqttReceiver.class.getName());

    private final IngestionConfig config;
    private final MeasurementMessageHandler handler;
    private final IngestionCounters counters;
    private final DetectionEventHandler detectorEvents;
    private final PredictionMessageHandler predictions;
    private final SequenceTracker sequences;
    private final long reconnectDelayMs;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean();
    private final ArrayBlockingQueue<PredictionAttempt> predictionQueue = new ArrayBlockingQueue<>(128);

    private record PredictionAttempt(byte[] payload, int attempts, long dueNanos) { }

    private volatile MqttAsyncClient client;
    private ScheduledExecutorService scheduler;

    protected MqttReceiver() {
        this.config = null;
        this.handler = null;
        this.counters = null;
        this.detectorEvents = null;
        this.predictions = null;
        this.sequences = null;
        this.reconnectDelayMs = DEFAULT_RECONNECT_DELAY_MS;
    }

    @Inject
    public MqttReceiver(
            IngestionConfig config,
            MeasurementMessageHandler handler,
            IngestionCounters counters,
            DetectionEventHandler detectorEvents,
            PredictionMessageHandler predictions,
            SequenceTracker sequences) {
        this(config, handler, counters, detectorEvents, predictions, sequences, DEFAULT_RECONNECT_DELAY_MS);
    }

    MqttReceiver(
            IngestionConfig config,
            MeasurementMessageHandler handler,
            IngestionCounters counters,
            long reconnectDelayMs) {
        this(config, handler, counters, null, null, new SequenceTracker(), reconnectDelayMs);
    }

    private MqttReceiver(IngestionConfig config, MeasurementMessageHandler handler, IngestionCounters counters,
                         DetectionEventHandler detectorEvents, PredictionMessageHandler predictions,
                         SequenceTracker sequences, long reconnectDelayMs) {
        this.config = config;
        this.handler = handler;
        this.counters = counters;
        this.detectorEvents = detectorEvents;
        this.predictions = predictions;
        this.sequences = sequences;
        this.reconnectDelayMs = reconnectDelayMs;
    }

    public void onStart(@Observes @Initialized(ApplicationScoped.class) Object event) {
        start();
    }

    public void start() {
        if (!config.isEnabled()) {
            LOG.info("MQTT ingestion is disabled (MQTT_ENABLED=false)");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        scheduler = Executors.newScheduledThreadPool(predictions == null ? 1 : 2, runnable -> {
            Thread thread = new Thread(runnable, "mqtt-receiver");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.schedule(this::connect, 0L, TimeUnit.MILLISECONDS);
        if (detectorEvents != null) {
            scheduler.scheduleWithFixedDelay(this::publishPendingNotifications, 250, 250, TimeUnit.MILLISECONDS);
        }
        if (predictions != null) {
            scheduler.scheduleWithFixedDelay(this::persistPredictions, 250, 250, TimeUnit.MILLISECONDS);
        }
    }

    @PreDestroy
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        counters.setConnected(false);
        MqttAsyncClient current = client;
        if (current != null) {
            try {
                if (current.isConnected()) {
                    current.disconnect().waitForCompletion(2_000L);
                }
            } catch (MqttException e) {
                LOG.fine("MQTT disconnect during shutdown failed: " + e.getMessage());
            }
            try {
                current.close();
            } catch (MqttException e) {
                LOG.fine("MQTT client close during shutdown failed: " + e.getMessage());
            }
        }
        ScheduledExecutorService currentScheduler = scheduler;
        if (currentScheduler != null) {
            currentScheduler.shutdownNow();
        }
    }

    private void connect() {
        if (!running.get()) {
            return;
        }
        try {
            MqttAsyncClient current = client;
            if (current == null) {
                current = new MqttAsyncClient(
                        config.brokerUrl(),
                        config.clientId(),
                        new MemoryPersistence());
                current.setCallback(new ReceiverCallback());
                client = current;
            }

            MqttConnectOptions options = new MqttConnectOptions();
            options.setCleanSession(config.cleanSession());
            options.setAutomaticReconnect(false);
            options.setConnectionTimeout(10);
            options.setKeepAliveInterval(30);
            if (config.username() != null) {
                options.setUserName(config.username());
            }
            if (config.password() != null) {
                options.setPassword(config.password().toCharArray());
            }

            LOG.info("Connecting MQTT receiver to " + config.brokerUrl()
                    + " as " + config.clientId());
            if (!current.isConnected()) {
                current.connect(options).waitForCompletion(CONNECT_TIMEOUT_MS);
            }
            current.subscribe(config.topic(), config.qos()).waitForCompletion(CONNECT_TIMEOUT_MS);
            if (detectorEvents != null) {
                current.subscribe(DetectionEventHandler.EVENTS_TOPIC, 1).waitForCompletion(CONNECT_TIMEOUT_MS);
            }
            if (predictions != null) {
                current.subscribe(PredictionMessageHandler.PREDICTIONS_TOPIC, 1).waitForCompletion(CONNECT_TIMEOUT_MS);
            }
            counters.setConnected(true);
            LOG.info("Subscribed to " + config.topic() + " with QoS " + config.qos());
        } catch (MqttException | RuntimeException e) {
            LOG.warning("MQTT connection failed: " + e.getClass().getSimpleName()
                    + "; retrying in " + reconnectDelayMs + " ms");
            scheduleReconnect();
        }
    }

    private void scheduleReconnect() {
        if (!running.get() || !reconnectScheduled.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService currentScheduler = scheduler;
        if (currentScheduler == null) {
            reconnectScheduled.set(false);
            return;
        }
        currentScheduler.schedule(() -> {
            reconnectScheduled.set(false);
            connect();
        }, reconnectDelayMs, TimeUnit.MILLISECONDS);
    }

    private final class ReceiverCallback implements MqttCallback {

        @Override
        public void connectionLost(Throwable cause) {
            counters.setConnected(false);
            if (!running.get()) {
                return;
            }
            LOG.warning("MQTT connection lost: "
                    + (cause == null ? "unknown" : cause.getClass().getSimpleName()));
            scheduleReconnect();
        }

        @Override
        public void messageArrived(String topic, MqttMessage message) {
            if (detectorEvents != null && DetectionEventHandler.EVENTS_TOPIC.equals(topic)) {
                try {
                    detectorEvents.handle(message.getPayload());
                } catch (RuntimeException e) {
                    LOG.warning("Detection event persistence failed: " + e.getClass().getSimpleName());
                }
                return;
            }
            if (predictions != null && PredictionMessageHandler.PREDICTIONS_TOPIC.equals(topic)) {
                byte[] payload = message.getPayload();
                if (payload.length <= PredictionMessageHandler.MAX_PAYLOAD_BYTES
                        && !predictionQueue.offer(new PredictionAttempt(payload, 0, System.nanoTime()))) {
                    LOG.warning("Prediction persistence queue full");
                }
                return;
            }
            counters.messageReceived();
            try {
                IngestionResult result = handler.handle(topic, message.getPayload());
                switch (result.status()) {
                    case SAVED -> {
                        counters.saved();
                        if (sequences != null && result.sequence() != null
                                && sequences.recordAndCheckLate(result.deviceId(), result.bootId(), result.sequence())) {
                            // Stored as history, but the duration rules only see ordered samples.
                            counters.outOfOrder();
                        }
                    }
                    case DUPLICATE -> counters.duplicate();
                    case REJECTED -> {
                        if ("store_failed".equals(result.reason())) {
                            counters.storeFailed(result.reason());
                        } else {
                            counters.rejected(result.reason());
                            publishRejection(result);
                        }
                    }
                }
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Unexpected ingestion failure: " + e.getClass().getSimpleName());
                counters.storeFailed("handler_failure");
            }
        }

        @Override
        public void deliveryComplete(IMqttDeliveryToken token) {
        }
    }

    private void persistPredictions() {
        int batch = Math.min(predictionQueue.size(), 8);
        for (int i = 0; i < batch; i++) {
            PredictionAttempt pending = predictionQueue.poll();
            if (pending == null) return;
            if (System.nanoTime() - pending.dueNanos() < 0) {
                if (!predictionQueue.offer(pending)) LOG.warning("Prediction persistence queue full during retry");
                continue;
            }
            try {
                predictions.handle(pending.payload());
            } catch (RuntimeException e) {
                int attempts = pending.attempts() + 1;
                long delay = TimeUnit.MILLISECONDS.toNanos(250L << attempts);
                if (attempts >= MAX_PREDICTION_ATTEMPTS || !predictionQueue.offer(
                        new PredictionAttempt(pending.payload(), attempts, System.nanoTime() + delay))) {
                    LOG.warning("Prediction persistence retries exhausted: " + e.getClass().getSimpleName());
                }
            }
        }
    }

    private void publishRejection(IngestionResult result) {
        String prefix = config.rejectedTopicPrefix();
        MqttAsyncClient current = client;
        if (prefix == null || current == null || !current.isConnected()) return;
        try {
            current.publish(RejectionEvent.topic(prefix, result.deviceId()),
                    RejectionEvent.payload(result, Instant.now()), 1, false);
        } catch (MqttException e) {
            LOG.fine("Could not publish rejection event: " + e.getReasonCode());
        }
    }

    private void publishPendingNotifications() {
        MqttAsyncClient current = client;
        if (!running.get() || current == null || !current.isConnected()) return;
        try {
            for (Measurement measurement : handler.pendingNotifications(16)) {
                current.publish(DetectionEventHandler.PERSISTED_PREFIX + measurement.deviceId(),
                        PersistedMessage.fromStored(measurement), 1, false).waitForCompletion(2_000);
                handler.notificationDelivered(measurement);
            }
        } catch (MqttException | RuntimeException e) {
            LOG.fine("Persisted notification deferred: " + e.getClass().getSimpleName());
        }
    }
}
