package com.smartcare.api.persistence;

import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.IndexOptions;
import com.smartcare.core.audit.AuditCollection;
import com.smartcare.core.audit.AuditEvent;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaInitializerTest {

    private static MongoClient client;
    private static MongoDatabase database;

    @BeforeAll
    static void connect() {
        client = MongoTestSupport.newClient();
        Assumptions.assumeTrue(MongoTestSupport.reachable(client),
                "MongoDB not reachable at " + MongoTestSupport.URI + " - skipping integration tests");
        database = client.getDatabase(MongoTestSupport.DATABASE);
    }

    @AfterAll
    static void close() {
        if (client != null) {
            client.close();
        }
    }

    @BeforeEach
    void freshSchema() {
        database.drop();
        assertTrue(new SchemaInitializer(database).initialize());
    }

    private Document validDocument() {
        return new Document()
                .append("deviceId", "sc-001")
                .append("bootId", "boot-A")
                .append("sequence", 1L)
                .append("acquiredAt", new Date())
                .append("receivedAt", new Date())
                .append("heartRate", 75)
                .append("spo2", 98)
                .append("quality", "good")
                .append("reason", null)
                .append("clockStatus", "synced")
                .append("source", "simulated")
                .append("patientId", null)
                .append("schemaVersion", 1);
    }

    @Test
    void rejectsDocumentMissingAcquiredAt() {
        Document document = validDocument();
        document.remove("acquiredAt");
        assertThrows(MongoWriteException.class,
                () -> database.getCollection("measurements").insertOne(document));
    }

    @Test
    void rejectsGoodQualityWithStringHeartRate() {
        Document document = validDocument();
        document.put("heartRate", "seventy-five");
        assertThrows(MongoWriteException.class,
                () -> database.getCollection("measurements").insertOne(document));
    }

    @Test
    void rejectsInvalidQualityWithMissingReason() {
        Document document = validDocument();
        document.put("quality", "invalid");
        document.put("heartRate", null);
        document.put("spo2", null);
        document.remove("reason");
        assertThrows(MongoWriteException.class,
                () -> database.getCollection("measurements").insertOne(document));
    }

    @Test
    void rejectsInvalidQualityWithEmptyReason() {
        Document document = validDocument();
        document.put("quality", "invalid");
        document.put("heartRate", null);
        document.put("spo2", null);
        document.put("reason", "");
        assertThrows(MongoWriteException.class,
                () -> database.getCollection("measurements").insertOne(document));
    }

    @Test
    void acceptsInt32Sequence() {
        Document document = validDocument();
        document.put("sequence", 1);
        assertDoesNotThrow(() -> database.getCollection("measurements").insertOne(document));
    }

    @Test
    void auditEventsTakeTheSchemaFieldsAndNothingElse() {
        var events = database.getCollection(AuditCollection.NAME);
        Document valid = AuditEvent.builder(AuditEvent.API, "measurements.read").actor("prof-1", "PROFESSIONAL")
                .target("patient", "patient-1", "patient-1").build(200).toDocument();
        assertDoesNotThrow(() -> events.insertOne(new Document(valid)));

        // Each refused copy has a new string _id, so only the change under test can refuse it.
        Document withValue = new Document(valid).append("heartRate", 75);
        withValue.put("_id", UUID.randomUUID().toString());
        assertThrows(MongoWriteException.class, () -> events.insertOne(withValue));
        Document withSession = new Document(valid);
        withSession.put("_id", UUID.randomUUID().toString());
        withSession.put("actor", new Document("userId", "prof-1").append("role", "PROFESSIONAL").append("sessionId", "s-1"));
        assertThrows(MongoWriteException.class, () -> events.insertOne(withSession));
        Document badOutcome = new Document(valid);
        badOutcome.put("_id", UUID.randomUUID().toString());
        badOutcome.put("outcome", "maybe");
        assertThrows(MongoWriteException.class, () -> events.insertOne(badOutcome));

        List<String> indexNames = new ArrayList<>();
        events.listIndexes().forEach(index -> indexNames.add(index.getString("name")));
        assertTrue(indexNames.containsAll(List.of("ix_audit_at", "ix_audit_actor_at", "ix_audit_patient_at")), indexNames.toString());
        assertEquals(1, events.countDocuments());
    }

    @Test
    void initializeTwiceIsIdempotentAndDoesNotDuplicateIndexes() {
        assertTrue(new SchemaInitializer(database).initialize());

        List<String> indexNames = new ArrayList<>();
        database.getCollection("measurements").listIndexes()
                .forEach(index -> indexNames.add(index.getString("name")));

        assertEquals(1, indexNames.stream().filter("uq_device_boot_sequence"::equals).count());
        assertEquals(1, indexNames.stream().filter("ix_patient_time_id"::equals).count());
    }

    @Test
    void pagingIndexesEndWithIdAndReplaceTheirTwoFieldPrefixes() {
        // A database created before TASK 04 still has the two-field indexes.
        database.getCollection("measurements").createIndex(new Document("patientId", 1).append("acquiredAt", -1),
                new IndexOptions().name("ix_patient_time"));
        database.getCollection("alerts").createIndex(new Document("patientId", 1).append("confirmedAt", -1),
                new IndexOptions().name("ix_alert_patient_time"));
        database.getCollection("ml_predictions").createIndex(new Document("assignmentId", 1).append("createdAt", -1),
                new IndexOptions().name("ix_prediction_assignment_time"));
        assertTrue(new SchemaInitializer(database).initialize());

        assertEquals(new Document("patientId", 1).append("acquiredAt", -1).append("_id", -1),
                keys("measurements", "ix_patient_time_id"));
        assertEquals(new Document("patientId", 1).append("confirmedAt", -1).append("_id", -1),
                keys("alerts", "ix_alert_patient_time_id"));
        assertEquals(new Document("assignmentId", 1).append("createdAt", -1).append("_id", -1),
                keys("ml_predictions", "ix_prediction_assignment_time_id"));
        assertNull(keys("measurements", "ix_patient_time"));
        assertNull(keys("alerts", "ix_alert_patient_time"));
        assertNull(keys("ml_predictions", "ix_prediction_assignment_time"));
    }

    private Document keys(String collection, String indexName) {
        for (Document index : database.getCollection(collection).listIndexes()) {
            if (indexName.equals(index.getString("name"))) {
                return index.get("key", Document.class);
            }
        }
        return null;
    }

    @Test
    void uqDeviceOpenOwnershipAllowsOnlyOneOpenRecord() {
        Document openNull = new Document("deviceId", "sc-001")
                .append("patientId", "patient-A")
                .append("validFrom", new Date(1_700_000_000_000L))
                .append("validTo", null);
        database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP).insertOne(openNull);

        Document anotherOpenNull = new Document("deviceId", "sc-001")
                .append("patientId", "patient-B")
                .append("validFrom", new Date(1_700_000_100_000L))
                .append("validTo", null);
        assertThrows(MongoWriteException.class,
                () -> database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP).insertOne(anotherOpenNull));

        Document openMissing = new Document("deviceId", "sc-002")
                .append("patientId", "patient-A")
                .append("validFrom", new Date(1_700_000_000_000L));
        database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP).insertOne(openMissing);
        Document anotherOpenMissing = new Document("deviceId", "sc-002")
                .append("patientId", "patient-B")
                .append("validFrom", new Date(1_700_000_100_000L));
        assertThrows(MongoWriteException.class,
                () -> database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP).insertOne(anotherOpenMissing));

        Document closed = new Document("deviceId", "sc-003")
                .append("patientId", "patient-A")
                .append("validFrom", new Date(1_700_000_000_000L))
                .append("validTo", new Date(1_700_000_050_000L));
        Document openForSameDevice = new Document("deviceId", "sc-003")
                .append("patientId", "patient-B")
                .append("validFrom", new Date(1_700_000_100_000L))
                .append("validTo", null);
        assertDoesNotThrow(() -> {
            database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP).insertOne(closed);
            database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP).insertOne(openForSameDevice);
        });
    }
}
