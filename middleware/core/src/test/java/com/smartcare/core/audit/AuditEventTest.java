package com.smartcare.core.audit;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import com.smartcare.core.web.RequestContext;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditEventTest {

    private static final AuthenticatedIdentity PROFESSIONAL =
            new AuthenticatedIdentity("prof-1", Roles.PROFESSIONAL, "csrf-secret", Instant.parse("2026-12-05T12:00:00Z"));

    @Test
    void anEventHoldsTheSchemaFieldsOnlyAndNoSecret() {
        AuditEvent event;
        try (RequestContext.Scope scope = RequestContext.open("0123456789abcdef0123456789abcdef", "Mobile")) {
            event = AuditEvent.builder(AuditEvent.API, "measurements.read").actor(PROFESSIONAL)
                    .target("patient", "patient-1", "patient-1").build(200);
        }
        Document document = event.toDocument();
        assertEquals(Set.copyOf(AuditCollection.FIELDS), document.keySet());
        assertEquals("0123456789abcdef0123456789abcdef", document.getString("requestId"));
        assertEquals("mobile", document.getString("client"));
        assertEquals(new Document("userId", "prof-1").append("role", Roles.PROFESSIONAL), document.get("actor"));
        assertEquals(new Document("type", "patient").append("id", "patient-1").append("patientId", "patient-1"),
                document.get("target"));
        assertEquals("allowed", document.getString("outcome"));
        assertEquals(200, document.getInteger("status"));
        assertTrue(!document.toJson().contains("csrf-secret"), "the CSRF token must never be stored");
    }

    @Test
    void theOutcomeFollowsTheStatus() {
        assertEquals("allowed", event(204).outcome());
        assertEquals("denied", event(401).outcome());
        assertEquals("denied", event(404).outcome());
        assertEquals("denied", event(429).outcome());
        assertEquals("error", event(503).outcome());
    }

    @Test
    void anAnonymousRefusalHasNoActor() {
        Document actor = (Document) AuditEvent.builder(AuditEvent.IAM, "auth.logout").actor((Object) null)
                .build(401).toDocument().get("actor");
        assertNull(actor.getString("userId"));
        assertNull(actor.getString("role"));
    }

    @Test
    void invalidEventsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> AuditEvent.builder("other", "alerts.read").build(200));
        assertThrows(IllegalArgumentException.class, () -> AuditEvent.builder(AuditEvent.API, "Alerts Read").build(200));
        assertThrows(IllegalArgumentException.class, () -> AuditEvent.builder(AuditEvent.API, "alerts.read").build(600));
    }

    private static AuditEvent event(int status) {
        return AuditEvent.builder(AuditEvent.API, "alerts.read").build(status);
    }
}
