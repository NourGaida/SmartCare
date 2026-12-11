package com.smartcare.api.ingestion;

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.util.logging.Logger;

/**
 * A dedicated persistent MQTT session lets Mosquitto redeliver an unacknowledged
 * prediction across a WAR restart without interrupting raw ingestion or rule alerts.
 */
final class PredictionSubscriber implements MqttCallback {
    private static final Logger LOG = Logger.getLogger(PredictionSubscriber.class.getName());
    private static final long CONNECT_TIMEOUT_MS = 10_000;

    private final IngestionConfig config;
    private final PredictionMessageHandler handler;
    private MqttAsyncClient client;
    private volatile boolean subscribed;
    private boolean closed;

    PredictionSubscriber(IngestionConfig config, PredictionMessageHandler handler) {
        this.config = config;
        this.handler = handler;
    }

    synchronized void connectIfNeeded() {
        if (closed || subscribed) {
            return;
        }
        try {
            if (client == null) {
                client = new MqttAsyncClient(config.brokerUrl(), config.clientId() + "-predictions",
                        new MemoryPersistence());
                client.setCallback(this);
            }
            if (!client.isConnected()) {
                MqttConnectOptions options = new MqttConnectOptions();
                options.setCleanSession(false);
                if (config.username() != null) {
                    options.setUserName(config.username());
                }
                if (config.password() != null) {
                    options.setPassword(config.password().toCharArray());
                }
                client.connect(options).waitForCompletion(CONNECT_TIMEOUT_MS);
            }
            subscribed = true;
            client.subscribe(PredictionMessageHandler.PREDICTIONS_TOPIC, 1).waitForCompletion(CONNECT_TIMEOUT_MS);
        } catch (MqttException | RuntimeException e) {
            subscribed = false;
            LOG.warning("Prediction MQTT subscription unavailable: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) {
        // Paho sends PUBACK only after this method returns. Invalid input is terminal.
        // A storage exception closes this connection without ACK, so the broker can retry.
        handler.handle(message.getPayload());
    }

    @Override
    public void connectionLost(Throwable cause) {
        subscribed = false;
        LOG.warning("Prediction MQTT session interrupted; pending deliveries will be retried");
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
        // This client only subscribes.
    }

    synchronized void close() {
        closed = true;
        subscribed = false;
        if (client == null) {
            return;
        }
        try {
            if (client.isConnected()) {
                client.disconnect().waitForCompletion(2_000);
            }
        } catch (MqttException e) {
            LOG.fine("Prediction MQTT disconnect failed: " + e.getClass().getSimpleName());
        }
        try {
            client.close();
        } catch (MqttException e) {
            LOG.fine("Prediction MQTT close failed: " + e.getClass().getSimpleName());
        } finally {
            client = null;
        }
    }
}
