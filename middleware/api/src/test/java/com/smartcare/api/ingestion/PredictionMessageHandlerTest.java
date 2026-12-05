package com.smartcare.api.ingestion;

import com.smartcare.api.persistence.MlPrediction;
import com.smartcare.api.persistence.SaveResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PredictionMessageHandlerTest {

    private FakeStore store;
    private PredictionMessageHandler handler;

    @BeforeEach
    void setUp() {
        store = new FakeStore();
        handler = new PredictionMessageHandler(store);
    }

    private static byte[] bytes(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void storesAValidPrediction() {
        String json = "{\"predictionId\":\"p1_x\",\"deviceId\":\"d1\",\"assignmentId\":\"a1_y\","
                + "\"windowStart\":10,\"windowEnd\":14,\"windowSize\":5,\"anomalyScore\":0.3,"
                + "\"threshold\":0.1,\"isAnomaly\":true,\"modelChecksum\":\"abc\",\"mode\":\"shadow\","
                + "\"clinicalAlert\":false,\"createdAt\":\"2026-01-01T00:00:00Z\"}";
        assertTrue(handler.handle(bytes(json)));

        MlPrediction p = store.saved;
        assertNotNull(p);
        assertEquals("p1_x", p.predictionId());
        assertEquals("d1", p.deviceId());
        assertEquals("a1_y", p.assignmentId());
        assertEquals(14L, p.windowEnd());
        assertEquals(0.3, p.anomalyScore());
        assertTrue(p.isAnomaly());
        assertFalse(p.clinicalAlert());
        // createdAt is stamped server-side, not taken from the (untrusted) payload.
        assertNotNull(p.createdAt());
    }

    @Test
    void forcesClinicalAlertFalseEvenWhenThePayloadClaimsTrue() {
        String json = "{\"predictionId\":\"p1_x\",\"deviceId\":\"d1\",\"anomalyScore\":9.9,"
                + "\"isAnomaly\":true,\"mode\":\"shadow\",\"clinicalAlert\":true}";
        assertTrue(handler.handle(bytes(json)));
        assertFalse(store.saved.clinicalAlert());
    }

    @Test
    void rejectsPayloadsMissingRequiredFields() {
        assertFalse(handler.handle(bytes("{\"deviceId\":\"d1\",\"anomalyScore\":1.0}")));
        assertFalse(handler.handle(bytes("{\"predictionId\":\"p\",\"anomalyScore\":1.0}")));
        assertFalse(handler.handle(bytes("{\"predictionId\":\"p\",\"deviceId\":\"d\"}")));
        assertNull(store.saved);
    }

    @Test
    void rejectsNonJsonAndEmptyPayloads() {
        assertFalse(handler.handle(bytes("not json")));
        assertFalse(handler.handle(new byte[0]));
        assertNull(store.saved);
    }

    private static final class FakeStore implements PredictionStore {
        private MlPrediction saved;

        @Override
        public SaveResult save(MlPrediction prediction) {
            this.saved = prediction;
            return SaveResult.SAVED;
        }
    }
}
