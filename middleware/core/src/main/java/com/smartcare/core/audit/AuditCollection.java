package com.smartcare.core.audit;

import com.mongodb.MongoCommandException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.IndexModel;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.ValidationAction;
import com.mongodb.client.model.ValidationLevel;
import com.mongodb.client.model.ValidationOptions;
import com.smartcare.core.persistence.CollectionNames;
import org.bson.Document;

import java.util.Arrays;
import java.util.List;

/**
 * The {@code audit_events} collection (ADR-0015): validator and indexes. Both WARs write to it,
 * so both schema initializers call {@link #ensure}; it is idempotent. The validator refuses any
 * field outside the event schema, so no measurement value, secret or token can be stored.
 */
public final class AuditCollection {

    public static final String NAME = CollectionNames.AUDIT_EVENTS;
    public static final List<String> FIELDS = List.of(
            "_id", "at", "requestId", "service", "actor", "client", "action", "target", "outcome", "status");
    private static final int NAMESPACE_EXISTS = 48;

    private AuditCollection() {
    }

    public static void ensure(MongoDatabase database) {
        Document validator = new Document("$jsonSchema", schema());
        try {
            database.createCollection(NAME, new CreateCollectionOptions().validationOptions(new ValidationOptions()
                    .validator(validator).validationAction(ValidationAction.ERROR).validationLevel(ValidationLevel.STRICT)));
        } catch (MongoCommandException e) {
            if (e.getErrorCode() != NAMESPACE_EXISTS) {
                throw e;
            }
            database.runCommand(new Document("collMod", NAME).append("validator", validator)
                    .append("validationAction", "error").append("validationLevel", "strict"));
        }
        MongoCollection<Document> events = database.getCollection(NAME);
        for (IndexModel index : indexes()) {
            events.createIndex(index.getKeys(), index.getOptions());
        }
    }

    static List<IndexModel> indexes() {
        return List.of(
                new IndexModel(new Document("at", -1), new IndexOptions().name("ix_audit_at")),
                new IndexModel(new Document("actor.userId", 1).append("at", -1), new IndexOptions().name("ix_audit_actor_at")),
                new IndexModel(new Document("target.patientId", 1).append("at", -1), new IndexOptions().name("ix_audit_patient_at")));
    }

    static Document schema() {
        Document nullableString = new Document("bsonType", List.of("string", "null"));
        return new Document("bsonType", "object")
                .append("required", FIELDS)
                .append("additionalProperties", false)
                .append("properties", new Document()
                        .append("_id", new Document("bsonType", "string"))
                        .append("at", new Document("bsonType", "date"))
                        .append("requestId", new Document("bsonType", "string")
                                .append("pattern", "^([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|[0-9a-f]{32})$"))
                        .append("service", new Document("enum", List.of(AuditEvent.API, AuditEvent.IAM)))
                        .append("actor", new Document("bsonType", "object")
                                .append("required", List.of("userId", "role"))
                                .append("additionalProperties", false)
                                .append("properties", new Document()
                                        .append("userId", nullableString)
                                        .append("role", new Document("enum", Arrays.asList("PATIENT", "PROFESSIONAL", "ADMIN", null)))))
                        .append("client", new Document("bsonType", "string").append("maxLength", 32))
                        .append("action", new Document("bsonType", "string").append("pattern", "^[a-z]+(\\.[a-z]+)+$"))
                        .append("target", new Document("bsonType", "object")
                                .append("required", List.of("type", "id", "patientId"))
                                .append("additionalProperties", false)
                                .append("properties", new Document()
                                        .append("type", new Document("bsonType", "string"))
                                        .append("id", nullableString)
                                        .append("patientId", nullableString)))
                        .append("outcome", new Document("enum", List.of("allowed", "denied", "error")))
                        .append("status", new Document("bsonType", "int").append("minimum", 100).append("maximum", 599)));
    }
}
