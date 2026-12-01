package com.smartcare.api.ingestion;

import com.smartcare.api.persistence.MlPrediction;
import com.smartcare.core.persistence.SchemaNotReadyException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.logging.Logger;

/**
 * Persists experimental ML predictions received on {@code smartcare/v1/ml/predictions}.
 *
 * <p>The payload is treated as untrusted: {@code clinicalAlert} is always stored as false and
 * {@code createdAt} is stamped server-side, so nothing the ML worker sends can turn a shadow
 * score into a clinical signal (§15). Storage is idempotent on {@code predictionId}.
 */
@ApplicationScoped
public class PredictionMessageHandler {

    public static final String PREDICTIONS_TOPIC = "smartcare/v1/ml/predictions";
    static final int MAX_PAYLOAD_BYTES = 8 * 1024;

    private static final Logger LOG = Logger.getLogger(PredictionMessageHandler.class.getName());

    private final PredictionStore store;

    protected PredictionMessageHandler() {
        this.store = null;
    }

    @Inject
    public PredictionMessageHandler(PredictionStore store) {
        this.store = store;
    }

    /** Returns true when the prediction was stored (or already present), false when rejected. */
    public boolean handle(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES) {
            return false;
        }
        JsonObject json;
        try (JsonReader reader = Json.createReader(new ByteArrayInputStream(payload))) {
            JsonValue value = reader.readValue();
            if (value == null || value.getValueType() != JsonValue.ValueType.OBJECT) {
                return false;
            }
            json = value.asJsonObject();
        } catch (JsonException | IllegalStateException e) {
            return false;
        }

        String predictionId = string(json, "predictionId");
        String deviceId = string(json, "deviceId");
        Double anomalyScore = number(json, "anomalyScore");
        if (predictionId == null || predictionId.isBlank()
                || deviceId == null || deviceId.isBlank() || anomalyScore == null) {
            return false;
        }

        String mode = string(json, "mode");
        MlPrediction prediction;
        try {
            prediction = new MlPrediction(
                    predictionId,
                    deviceId,
                    string(json, "assignmentId"),
                    longValue(json, "windowStart"),
                    longValue(json, "windowEnd"),
                    (int) longValue(json, "windowSize"),
                    anomalyScore,
                    number(json, "threshold"),
                    json.getBoolean("isAnomaly", false),
                    string(json, "modelChecksum"),
                    mode == null || mode.isBlank() ? "shadow" : mode,
                    false,                 // never trust an incoming clinicalAlert
                    Instant.now());        // server-authoritative timestamp
        } catch (IllegalArgumentException e) {
            return false;
        }

        try {
            store.save(prediction);
            return true;
        } catch (SchemaNotReadyException e) {
            LOG.warning("Prediction store not ready; dropping " + predictionId);
            return false;
        } catch (RuntimeException e) {
            LOG.warning("Prediction store failure for " + predictionId + ": " + e.getClass().getSimpleName());
            return false;
        }
    }

    private static String string(JsonObject json, String name) {
        JsonValue value = json.get(name);
        return value == null || value.getValueType() != JsonValue.ValueType.STRING
                ? null : ((JsonString) value).getString();
    }

    private static Double number(JsonObject json, String name) {
        JsonValue value = json.get(name);
        return value == null || value.getValueType() != JsonValue.ValueType.NUMBER
                ? null : ((JsonNumber) value).doubleValue();
    }

    private static long longValue(JsonObject json, String name) {
        JsonValue value = json.get(name);
        return value == null || value.getValueType() != JsonValue.ValueType.NUMBER
                ? 0L : ((JsonNumber) value).longValue();
    }
}
