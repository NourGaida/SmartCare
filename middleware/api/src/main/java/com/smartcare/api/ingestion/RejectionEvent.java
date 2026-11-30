package com.smartcare.api.ingestion;

import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * Minimised rejection notice published on {@code smartcare/v1/rejected/<deviceId>},
 * replacing the Node-RED rejection output. Unlike the former flow it never echoes the
 * original payload, so malformed or hostile input is not re-broadcast.
 */
final class RejectionEvent {

    private static final Pattern SAFE_TOPIC_LEVEL = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private RejectionEvent() {
    }

    static String topic(String prefix, String deviceId) {
        String level = deviceId != null && SAFE_TOPIC_LEVEL.matcher(deviceId).matches() ? deviceId : "_invalid";
        return prefix + "/" + level;
    }

    static byte[] payload(IngestionResult result, Instant receivedAt) {
        JsonObjectBuilder json = Json.createObjectBuilder()
                .add("schemaVersion", 1)
                .add("reason", result.reason())
                .add("receivedAtUtc", receivedAt.toString());
        if (result.deviceId() != null && SAFE_TOPIC_LEVEL.matcher(result.deviceId()).matches()) {
            json.add("deviceId", result.deviceId());
        } else {
            json.addNull("deviceId");
        }
        if (result.sequence() != null) json.add("sequence", result.sequence());
        else json.addNull("sequence");
        return json.build().toString().getBytes(StandardCharsets.UTF_8);
    }
}
