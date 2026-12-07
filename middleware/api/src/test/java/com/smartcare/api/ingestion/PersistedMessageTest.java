package com.smartcare.api.ingestion;

import com.smartcare.api.ownership.AssignmentId;
import com.smartcare.api.persistence.Measurement;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

class PersistedMessageTest {

    private static JsonObject parse(byte[] bytes) {
        try (JsonReader reader = Json.createReader(new StringReader(new String(bytes, StandardCharsets.UTF_8)))) {
            return reader.readObject();
        }
    }

    @Test
    void addsTheAssignmentIdAndKeepsEveryExistingField() {
        byte[] raw = ("{\"schemaVersion\":1,\"deviceId\":\"d1\",\"bootId\":\"b1\","
                + "\"sequence\":3,\"heartRate\":80}").getBytes(StandardCharsets.UTF_8);

        JsonObject enriched = parse(PersistedMessage.withAssignmentId(raw, "a1_abc"));

        assertEquals("a1_abc", enriched.getString("assignmentId"));
        assertEquals("d1", enriched.getString("deviceId"));
        assertEquals("b1", enriched.getString("bootId"));
        assertEquals(3, enriched.getInt("sequence"));
        assertEquals(80, enriched.getInt("heartRate"));
    }

    @Test
    void leavesThePayloadUntouchedWhenThereIsNoAssignment() {
        byte[] raw = "{\"deviceId\":\"d1\"}".getBytes(StandardCharsets.UTF_8);
        assertSame(raw, PersistedMessage.withAssignmentId(raw, null));
        assertFalse(parse(PersistedMessage.withAssignmentId(raw, null)).containsKey("assignmentId"));
    }

    @Test
    void returnsRawBytesWhenThePayloadIsNotAJsonObject() {
        byte[] notObject = "[1,2,3]".getBytes(StandardCharsets.UTF_8);
        assertSame(notObject, PersistedMessage.withAssignmentId(notObject, "a1_abc"));
        byte[] garbage = "not json".getBytes(StandardCharsets.UTF_8);
        assertSame(garbage, PersistedMessage.withAssignmentId(garbage, "a1_abc"));
    }

    @Test
    void usesStoredOwnershipAndSendsOnlyThePostPersistenceContract() {
        Instant time = Instant.parse("2026-12-07T05:00:00Z");
        Measurement reading = new Measurement("d1", "boot", 9, time, time, null, null,
                "invalid", "no_finger", "synced", "simulated", "patient-fixture", 1);
        JsonObject persisted = parse(PersistedMessage.fromStored(reading));
        assertEquals(9, persisted.getInt("sequence"));
        assertEquals(time.toString(), persisted.getString("acquiredAtUtc"));
        assertEquals(AssignmentId.of("d1", "patient-fixture"), persisted.getString("assignmentId"));
        assertFalse(persisted.containsKey("patientId"));
        assertEquals(JsonValue.NULL, persisted.get("heartRate"));
        assertEquals("no_finger", persisted.getString("reason"));
        assertFalse(parse(PersistedMessage.withAssignmentId(
                "{\"assignmentId\":\"untrusted\"}".getBytes(StandardCharsets.UTF_8), null)).containsKey("assignmentId"));
    }
}
