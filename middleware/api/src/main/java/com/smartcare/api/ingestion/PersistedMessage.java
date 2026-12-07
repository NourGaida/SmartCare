package com.smartcare.api.ingestion;

import com.smartcare.api.ownership.AssignmentId;
import com.smartcare.api.persistence.Measurement;
import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/**
 * Builds the measurement payload re-published to {@code smartcare/v1/persisted/<deviceId>}
 * after a successful MongoDB write, adding the server-resolved {@code assignmentId} so the
 * rule detector and the ML consumer can key their windows on a trusted assignment identity.
 */
final class PersistedMessage {

    private PersistedMessage() {
    }

    static byte[] fromStored(Measurement measurement) {
        JsonObjectBuilder message = Json.createObjectBuilder()
                .add("schemaVersion", measurement.schemaVersion())
                .add("deviceId", measurement.deviceId()).add("bootId", measurement.bootId())
                .add("sequence", measurement.sequence()).add("acquiredAtUtc", measurement.acquiredAt().toString())
                .add("quality", measurement.quality()).add("clockStatus", measurement.clockStatus())
                .add("source", measurement.source());
        if (measurement.heartRate() == null) message.addNull("heartRate");
        else message.add("heartRate", measurement.heartRate());
        if (measurement.spo2() == null) message.addNull("spo2");
        else message.add("spo2", measurement.spo2());
        if (measurement.reason() == null) message.addNull("reason");
        else message.add("reason", measurement.reason());
        String assignment = AssignmentId.of(measurement.deviceId(), measurement.patientId());
        if (assignment != null) message.add("assignmentId", assignment);
        return message.build().toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Returns {@code raw} with a trusted {@code assignmentId} field added. The raw bytes are
     * returned unchanged when there is no assignment (unowned) or when the payload cannot be
     * parsed, so a best-effort notification never fails on enrichment.
     */
    static byte[] withAssignmentId(byte[] raw, String assignmentId) {
        if (raw == null || raw.length == 0) {
            return raw;
        }
        try (JsonReader reader = Json.createReader(new ByteArrayInputStream(raw))) {
            JsonValue value = reader.readValue();
            if (value == null || value.getValueType() != JsonValue.ValueType.OBJECT) {
                return raw;
            }
            JsonObjectBuilder builder = Json.createObjectBuilder(value.asJsonObject());
            if (assignmentId == null) {
                if (!value.asJsonObject().containsKey("assignmentId")) return raw;
                builder.remove("assignmentId");
            } else {
                builder.add("assignmentId", assignmentId);
            }
            return builder.build().toString().getBytes(StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return raw;
        }
    }
}
