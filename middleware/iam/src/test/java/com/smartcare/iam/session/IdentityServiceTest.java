package com.smartcare.iam.session;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import com.smartcare.iam.persistence.SessionRepository;
import com.smartcare.iam.persistence.UserRepository;
import org.bson.Document;
import org.junit.jupiter.api.*;

import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

class IdentityServiceTest {

    static MongoClient client;
    static MongoDatabase db;

    @BeforeAll
    static void setup() {
        client = com.mongodb.client.MongoClients.create(com.mongodb.MongoClientSettings.builder()
                .applyConnectionString(new com.mongodb.ConnectionString("mongodb://localhost:27017"))
                .applyToClusterSettings(b -> b.serverSelectionTimeout(2000, java.util.concurrent.TimeUnit.MILLISECONDS))
                .build());
        try { client.getDatabase("admin").runCommand(new Document("ping", 1)); }
        catch (Exception e) { Assumptions.abort("MongoDB not reachable"); }
        db = client.getDatabase("smartcare_test_identity");
    }

    @AfterAll
    static void tearDown() {
        try { if (db != null) db.drop(); } finally { if (client != null) client.close(); }
    }

    @BeforeEach
    void clean() { db.drop(); }

    private void user(String id, String role, boolean active) {
        db.getCollection("users").insertOne(new Document("userId", id).append("email", id + "@example.com")
                .append("passwordHash", "x").append("role", role).append("active", active)
                .append("displayName", "User " + id).append("createdAt", new Date()));
    }

    private IdentityService service(SessionService sessions) {
        return new IdentityService(sessions, new UserRepository(db));
    }

    @Test
    void resolvesCurrentRoleAndDisplayName() {
        user("u1", "PROFESSIONAL", true);
        SessionService sessions = new SessionService(new SessionRepository(db), SessionSettings.defaults());
        Session session = sessions.create("u1", "PROFESSIONAL");
        var resolved = service(sessions).resolve(session.sessionId()).orElseThrow();
        assertEquals("u1", resolved.identity().userId());
        assertEquals("PROFESSIONAL", resolved.identity().role());
        assertEquals(session.csrfToken(), resolved.identity().csrfToken());
        assertEquals("User u1", resolved.displayName());
    }

    @Test
    void roleChangeTakesEffectOnNextRequest() {
        user("u2", "PROFESSIONAL", true);
        SessionService sessions = new SessionService(new SessionRepository(db), SessionSettings.defaults());
        Session session = sessions.create("u2", "PROFESSIONAL");
        db.getCollection("users").updateOne(new Document("userId", "u2"),
                new Document("$set", new Document("role", "PATIENT")));
        assertEquals("PATIENT", service(sessions).resolve(session.sessionId()).orElseThrow().identity().role());
    }

    @Test
    void deactivatedAccountLosesItsSession() {
        user("u3", "PATIENT", true);
        SessionService sessions = new SessionService(new SessionRepository(db), SessionSettings.defaults());
        Session session = sessions.create("u3", "PATIENT");
        db.getCollection("users").updateOne(new Document("userId", "u3"),
                new Document("$set", new Document("active", false)));
        assertTrue(service(sessions).resolve(session.sessionId()).isEmpty());
        assertTrue(sessions.load(session.sessionId()).isEmpty(), "session must be revoked");
    }

    @Test
    void storedSessionKeyIsNotTheCookieValue() {
        user("u4", "PATIENT", true);
        SessionService sessions = new SessionService(new SessionRepository(db), SessionSettings.defaults());
        Session session = sessions.create("u4", "PATIENT");
        assertNull(db.getCollection("sessions").find(new Document("_id", session.sessionId())).first());
        assertEquals(1, db.getCollection("sessions").countDocuments(new Document("userId", "u4")));
        assertFalse(db.getCollection("sessions").find().first().toJson().contains(session.sessionId()));
    }
}
