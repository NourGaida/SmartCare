package com.smartcare.api.push;

import com.mongodb.*;
import com.mongodb.client.*;
import com.smartcare.api.persistence.*;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.persistence.UserDirectory;
import org.bson.Document;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static com.mongodb.client.model.Filters.eq;
import static org.junit.jupiter.api.Assertions.*;

/** Real MongoDB validators, indexes, upsert results and recipient queries. CI starts MongoDB. */
class PushMongoTest {
    static MongoClient client;
    static MongoDatabase database;
    PushSubscriptionRepository subscriptions;
    @BeforeAll static void connect() {
        client = MongoClients.create(MongoClientSettings.builder().applyConnectionString(new ConnectionString("mongodb://localhost:27017"))
                .applyToClusterSettings(settings -> settings.serverSelectionTimeout(1, TimeUnit.SECONDS)).build());
        try { client.getDatabase("admin").runCommand(new Document("ping", 1)); }
        catch (RuntimeException unavailable) {
            if ("true".equalsIgnoreCase(System.getenv("CI"))) fail("CI must provide MongoDB for push integration tests");
            Assumptions.abort("Local MongoDB unavailable; database integration is CI-ONLY");
        }
        database = client.getDatabase("smartcare_test_push_" + UUID.randomUUID().toString().replace("-", ""));
    }
    @BeforeEach void seed() {
        database.drop();
        MongoProvider provider = new MongoProvider() { @Override public MongoDatabase database() { return database; } };
        SchemaInitializer schema = new SchemaInitializer(provider); schema.ensureReady();
        subscriptions = new PushSubscriptionRepository(provider, schema);
    }
    @AfterAll static void close() {
        if (database != null) database.drop();
        if (client != null) client.close();
    }

    @Test void schemaIndexesAndValidatorAreEnforced() {
        var collection = database.getCollection(PushSubscriptionRepository.COLLECTION);
        List<Document> indexes = collection.listIndexes().into(new ArrayList<>());
        Document endpoint = indexes.stream().filter(index -> "uq_push_endpoint".equals(index.getString("name"))).findFirst().orElseThrow();
        assertEquals(true, endpoint.getBoolean("unique")); assertEquals(new Document("endpoint", 1), endpoint.get("key"));
        assertTrue(indexes.stream().anyMatch(index -> "ix_push_user".equals(index.getString("name"))));
        assertThrows(MongoWriteException.class, () -> collection.insertOne(new Document("userId", "a")));
        String id = register("a", "https://fcm.googleapis.com/a");
        Document row = collection.find(eq("_id", id)).first(); assertNotNull(row);
        assertThrows(MongoWriteException.class, () -> collection.insertOne(new Document(row).append("_id", UUID.randomUUID().toString())));
    }

    @Test void ownershipReassignmentCapAndConditionalExpiryUseRealMongoFilters() {
        String old = register("b", "https://fcm.googleapis.com/shared");
        for (int n = 0; n < 10; n++) register("a", "https://fcm.googleapis.com/" + n);
        assertThrows(PushSubscriptionRepository.LimitException.class, () -> register("a", "https://fcm.googleapis.com/shared"));
        assertEquals("b", subscriptions.find(old).orElseThrow().userId());
        var victim = subscriptions.list("a").getFirst();
        assertFalse(subscriptions.unsubscribe("b", victim.id(), ignored -> fail("must not audit another user's record")));
        assertTrue(subscriptions.unsubscribe("a", victim.id(), ignored -> {}));
        var beforeTransfer = subscriptions.find(old).orElseThrow();
        assertEquals(old, register("a", "https://fcm.googleapis.com/shared"));
        assertTrue(subscriptions.list("b").isEmpty()); assertEquals(10, subscriptions.list("a").size());
        assertFalse(subscriptions.expired(beforeTransfer, ignored -> fail("a stale HTTP response must not delete a transferred subscription")));
        var current = subscriptions.find(old).orElseThrow(); subscriptions.succeeded(current);
        assertNotNull(subscriptions.list("a").stream().filter(row -> old.equals(row.id())).findFirst().orElseThrow().lastSuccessAt());
        assertTrue(subscriptions.expired(current, ignored -> {})); assertTrue(subscriptions.find(old).isEmpty());
    }

    @Test void sendTimeRecipientsUseActiveAccountsCurrentAssignmentsAndPatientIdentity() {
        var users = database.getCollection("users");
        users.insertMany(List.of(user("patient", "PATIENT", true), user("assigned", "PROFESSIONAL", true),
                user("inactive", "PROFESSIONAL", false), user("wrong-role", "ADMIN", true), user("other", "PROFESSIONAL", true)));
        UserDirectory.ensure(database);
        var assignments = database.getCollection("assignments");
        for (String professional : List.of("assigned", "inactive", "wrong-role")) assignments.insertOne(
                new Document("professionalId", professional).append("patientId", "patient").append("createdAt", new Date()));
        CareRepository care = new CareRepository(database);
        assertEquals(Set.of("patient", "assigned"), care.pushRecipients("patient"));
        assignments.deleteOne(eq("professionalId", "assigned")); assertEquals(Set.of("patient"), care.pushRecipients("patient"));
        users.updateOne(eq("userId", "patient"), new Document("$set", new Document("active", false)));
        assertTrue(care.pushRecipients("patient").isEmpty()); assertTrue(care.pushRecipients("missing").isEmpty());
    }

    @Test void realUpsertReturnsTrueOnceAndFalseForReplays() {
        AlertRepository alerts = new AlertRepository(database); Instant now = Instant.now();
        Measurement row = new Measurement("device", "boot", 1, now, now, 125, 93, "good", null, "synced", "simulated", "patient", 1);
        String event = UUID.randomUUID().toString();
        assertTrue(alerts.confirm(event, "LOW_SPO2", row, now)); assertFalse(alerts.confirm(event, "LOW_SPO2", row, now));
        assertEquals(1, database.getCollection("alerts").countDocuments());
    }

    private String register(String user, String endpoint) {
        return subscriptions.subscribe(user, endpoint, PushFixtures.RECEIVER, PushFixtures.AUTH, "browser", ignored -> {}).id();
    }
    private static Document user(String id, String role, boolean active) {
        return new Document("userId", id).append("role", role).append("active", active).append("displayName", id);
    }
}
