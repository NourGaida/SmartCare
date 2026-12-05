package com.smartcare.api.persistence;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MlPredictionRepositoryTest {

    private static MongoClient client;
    private static MongoDatabase database;

    private SchemaInitializer initializer;
    private MlPredictionRepository repository;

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
    void reset() {
        database.drop();
        initializer = new SchemaInitializer(database);
        assertTrue(initializer.initialize());
        repository = new MlPredictionRepository(database, initializer);
    }

    private static MlPrediction prediction(String id, String deviceId) {
        return new MlPrediction(id, deviceId, "a1_y", 10, 14, 5,
                0.3, 0.1, true, "abc", "shadow", false, Instant.parse("2026-01-01T00:00:00Z"));
    }

    @Test
    void savesAndRetrievesByDevice() {
        assertEquals(SaveResult.SAVED, repository.save(prediction("p1", "d1")));
        List<MlPrediction> stored = repository.findByDevice("d1");
        assertEquals(1, stored.size());
        assertEquals("p1", stored.get(0).predictionId());
        assertEquals("a1_y", stored.get(0).assignmentId());
        assertFalse(stored.get(0).clinicalAlert());
    }

    @Test
    void isIdempotentOnPredictionId() {
        assertEquals(SaveResult.SAVED, repository.save(prediction("p1", "d1")));
        assertEquals(SaveResult.DUPLICATE, repository.save(prediction("p1", "d1")));
        assertEquals(1, repository.countAll());
    }

    @Test
    void keepsPredictionsForDifferentDevicesSeparate() {
        repository.save(prediction("p1", "d1"));
        repository.save(prediction("p2", "d2"));
        assertEquals(1, repository.findByDevice("d1").size());
        assertEquals(1, repository.findByDevice("d2").size());
    }
}
