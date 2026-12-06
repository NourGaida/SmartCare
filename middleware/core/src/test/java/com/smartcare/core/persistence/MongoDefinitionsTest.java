package com.smartcare.core.persistence;

import com.smartcare.core.audit.AuditCollection;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The deploy/mongo/*.json definitions packaged into core match what the Java code expects. */
class MongoDefinitionsTest {

    @Test
    void auditValidatorRequiresExactlyTheEventFieldsAndRefusesOthers() {
        Document definition = MongoDefinitions.load(MongoDefinitions.AUDIT_EVENTS);
        assertEquals(AuditCollection.NAME, definition.getString("collection"));
        Document schema = definition.get("validator", Document.class).get("$jsonSchema", Document.class);
        assertEquals(AuditCollection.FIELDS, schema.getList("required", String.class));
        assertEquals(new HashSet<>(AuditCollection.FIELDS), schema.get("properties", Document.class).keySet());
        assertEquals(Boolean.FALSE, schema.getBoolean("additionalProperties"));
        assertEquals("strict", definition.getString("validationLevel"));
        assertEquals("error", definition.getString("validationAction"));
        List<String> indexNames = definition.getList("indexes", Document.class).stream()
                .map(index -> index.getString("name")).toList();
        assertEquals(List.of("ix_audit_at", "ix_audit_actor_at", "ix_audit_patient_at"), indexNames);
        for (Document index : definition.getList("indexes", Document.class)) {
            assertEquals(Set.of("key", "name"), index.keySet(), "no TTL or other option on an audit index");
        }
    }

    @Test
    void userDirectoryExposesOnlyTheFourDirectoryFields() {
        Document definition = MongoDefinitions.load(MongoDefinitions.USER_DIRECTORY);
        assertEquals(UserDirectory.NAME, definition.getString("view"));
        assertEquals(CollectionNames.USERS, definition.getString("viewOn"));
        List<Document> pipeline = definition.getList("pipeline", Document.class);
        assertEquals(1, pipeline.size(), "a single $project stage");
        Document projection = pipeline.get(0).get("$project", Document.class);
        Set<String> exposed = new HashSet<>();
        projection.forEach((field, value) -> {
            if (((Number) value).intValue() == 1) exposed.add(field);
        });
        assertEquals(Set.copyOf(UserDirectory.FIELDS), exposed);
        assertEquals(0, ((Number) projection.get("_id")).intValue());
        for (String secret : List.of("passwordHash", "email", "createdAt")) {
            assertFalse(projection.containsKey(secret), secret);
        }
    }

    @Test
    void missingDefinitionFailsLoudly() {
        assertThrows(IllegalStateException.class, () -> MongoDefinitions.load("absent.json"));
    }
}
