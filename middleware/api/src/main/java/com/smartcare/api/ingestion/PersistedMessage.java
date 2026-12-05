package com.smartcare.api.ingestion;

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

    /**
     * Returns {@code raw} with a trusted {@code assignmentId} field added. The raw bytes are
     * returned unchanged when there is no assignment (unowned) or when the payload cannot be
     * parsed, so a best-effort notification never fails on enrichment.
     */
    static byte[] withAssignmentId(byte[] raw, String assignmentId) {
        if (assignmentId == null || raw == null || raw.length == 0) {
            return raw;
        }
        try (JsonReader reader = Json.createReader(new ByteArrayInputStream(raw))) {
            JsonValue value = reader.readValue();
            if (value == null || value.getValueType() != JsonValue.ValueType.OBJECT) {
                return raw;
            }
            JsonObjectBuilder builder = Json.createObjectBuilder(value.asJsonObject());
            builder.add("assignmentId", assignmentId);
            return builder.build().toString().getBytes(StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return raw;
        }
    }
}
