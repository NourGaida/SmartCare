package com.smartcare.api.push;

import com.mongodb.MongoClientSettings;
import com.mongodb.client.*;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.result.UpdateResult;
import com.smartcare.api.ingestion.*;
import com.smartcare.api.persistence.*;
import org.bson.*;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class DetectionPushTest {
    private static final String ID = "f18d8b32-5c0c-4ef8-8d23-32bbf26f9217";
    private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
    static class Measurements extends MeasurementRepository {
        @Override public Optional<Measurement> findByKey(String device, String boot, long sequence) {
            return Optional.of(new Measurement(device, boot, sequence, NOW, NOW, 125, 93, "good", null, "synced", "simulated", "trusted-patient", 1));
        }
    }
    static class Alerts extends AlertRepository {
        int resolutions;
        Alerts(MongoDatabase database) { super(database); }
        @Override public void resolve(String anomaly, Measurement measurement) { resolutions++; }
    }

    @Test void actualUpsertResultAloneControlsTheFirstInsertHookAndOtherPathsNeverOffer() {
        AtomicInteger updates = new AtomicInteger(); Set<String> stored = new HashSet<>();
        MongoCollection<?> collection = (MongoCollection<?>) Proxy.newProxyInstance(MongoCollection.class.getClassLoader(), new Class<?>[] {MongoCollection.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("updateOne")) throw new AssertionError(method.getName());
                    updates.incrementAndGet();
                    BsonDocument filter = ((Bson) args[0]).toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry());
                    assertEquals(new BsonDocument("_id", new BsonString(ID)), filter);
                    assertTrue(((UpdateOptions) args[2]).isUpsert());
                    Document fields = ((Document) args[1]).get("$setOnInsert", Document.class);
                    assertEquals("trusted-patient", fields.getString("patientId"));
                    return stored.add(ID) ? UpdateResult.acknowledged(0, 0L, new BsonString(ID)) : UpdateResult.acknowledged(1, 0L, null);
                });
        MongoDatabase database = (MongoDatabase) Proxy.newProxyInstance(MongoDatabase.class.getClassLoader(), new Class<?>[] {MongoDatabase.class},
                (proxy, method, args) -> { assertEquals("getCollection", method.getName()); return collection; });
        Alerts alerts = new Alerts(database); List<String> offered = new ArrayList<>();
        var handler = new DetectionEventHandler(new Measurements(), alerts, id -> { offered.add(id); return true; });
        byte[] confirmed = event("SUSTAINED_ANOMALY_CONFIRMED");
        handler.handle(confirmed); handler.handle(confirmed);
        assertEquals(2, updates.get()); assertEquals(List.of(ID), offered);
        handler.handle(event("ANOMALY_RESOLVED"));
        assertEquals(1, alerts.resolutions); assertEquals(List.of(ID), offered);
        var predictions = new PredictionMessageHandler(prediction -> SaveResult.SAVED);
        assertTrue(predictions.handle(("{\"predictionId\":\"prediction\",\"deviceId\":\"device\",\"assignmentId\":\"assignment\","
                + "\"windowStart\":1,\"windowEnd\":5,\"windowSize\":5,\"anomalyScore\":0.8,\"threshold\":0.1,"
                + "\"isAnomaly\":true,\"clinicalAlert\":true,\"mode\":\"shadow\"}").getBytes(StandardCharsets.UTF_8)));
        assertEquals(List.of(ID), offered);
    }

    @Test void disabledPushDoesNotPreventConfirmedAlertPersistence() {
        AtomicInteger saved = new AtomicInteger();
        var alerts = new AlertRepository() {
            @Override public boolean confirm(String id, String anomaly, Measurement measurement, Instant start) { saved.incrementAndGet(); return true; }
        };
        var push = new PushService(new PushConfig(Map.of()), null, null, null, null, new PushCounters(), null);
        new DetectionEventHandler(new Measurements(), alerts, push).handle(event("SUSTAINED_ANOMALY_CONFIRMED"));
        assertEquals(1, saved.get()); assertEquals(0, push.queued());
    }

    private static byte[] event(String type) {
        return ("{\"schemaVersion\":1,\"source\":\"smartcare-detector\",\"eventId\":\"" + ID + "\",\"eventType\":\"" + type
                + "\",\"deviceId\":\"device\",\"bootId\":\"boot\",\"sequence\":3,\"anomalyType\":\"LOW_SPO2\",\"patientId\":\"forged\"}")
                .getBytes(StandardCharsets.UTF_8);
    }
}
