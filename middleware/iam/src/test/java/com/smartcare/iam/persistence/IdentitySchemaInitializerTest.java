package com.smartcare.iam.persistence;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.smartcare.core.audit.AuditCollection;
import com.smartcare.core.persistence.CollectionNames;
import com.smartcare.core.persistence.UserDirectory;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** IAM's schema with MongoDB (CI-ONLY on the low-power laptop): users, the user_directory view, audit_events. */
class IdentitySchemaInitializerTest {

    private static MongoClient client;
    private static MongoDatabase database;

    @BeforeAll
    static void connect() {
        client = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://localhost:27017"))
                .applyToClusterSettings(settings -> settings.serverSelectionTimeout(2, TimeUnit.SECONDS)).build());
        try {
            client.getDatabase("admin").runCommand(new Document("ping", 1));
        } catch (RuntimeException error) {
            Assumptions.abort("MongoDB not reachable at localhost:27017");
        }
        database = client.getDatabase("smartcare_test_iam_schema_" + UUID.randomUUID().toString().replace("-", ""));
    }

    @AfterAll
    static void close() {
        try {
            if (database != null) database.drop();
        } finally {
            if (client != null) client.close();
        }
    }

    @BeforeEach
    void clean() {
        database.drop();
    }

    @Test
    void theDirectoryViewShowsFourFieldsAndNoSecret() {
        assertTrue(new IdentitySchemaInitializer(database).initialize());
        database.getCollection(CollectionNames.USERS).insertOne(new Document("userId", "p-1")
                .append("email", "p-1@smartcare.invalid").append("displayName", "Patient One")
                .append("passwordHash", "pbkdf2$secret-hash").append("role", "PATIENT")
                .append("active", true).append("createdAt", new Date()));

        List<Document> rows = database.getCollection(UserDirectory.NAME).find().into(new ArrayList<>());
        assertEquals(1, rows.size());
        assertEquals(Set.copyOf(UserDirectory.FIELDS), rows.get(0).keySet());
        assertFalse(rows.get(0).toJson().contains("secret-hash"));
        assertFalse(rows.get(0).toJson().contains("@smartcare.invalid"));
        assertEquals("Patient One", database.getCollection(UserDirectory.NAME)
                .find(new Document("userId", "p-1").append("role", "PATIENT").append("active", true))
                .first().getString("displayName"));
    }

    @Test
    void initializingTwiceIsHarmlessAndRepairsAnOutdatedView() {
        database.createView(UserDirectory.NAME, CollectionNames.USERS,
                List.of(new Document("$project", new Document("userId", 1).append("email", 1))));
        assertTrue(new IdentitySchemaInitializer(database).initialize());
        assertTrue(new IdentitySchemaInitializer(database).initialize());

        Document view = database.listCollections().filter(new Document("name", UserDirectory.NAME)).first();
        assertNotNull(view);
        assertEquals("view", view.getString("type"));
        String pipeline = view.get("options", Document.class).get("pipeline").toString();
        assertFalse(pipeline.contains("email"), "the outdated definition was replaced: " + pipeline);
        assertTrue(pipeline.contains("displayName"), pipeline);

        Document audit = database.listCollections().filter(new Document("name", AuditCollection.NAME)).first();
        assertNotNull(audit, "audit_events exists");
        assertNotNull(audit.get("options", Document.class).get("validator"), "with its validator");
    }
}
