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
import com.smartcare.core.persistence.MongoDefinitions;
import org.bson.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * The {@code audit_events} collection (ADR-0015): validator and indexes, defined once in
 * deploy/mongo/audit-events.json. The validator refuses any field outside the event schema, so
 * no measurement value, secret or token can be stored.
 *
 * <p>In production each JVM's MongoDB account may only insert into this collection (ADR-0017):
 * the deployment creates it with admin rights (deploy/scripts/mongo-accounts.sh), and
 * {@link #ensure} then only checks that it exists. With an account that may create it (tests,
 * the one-JVM stack), {@link #ensure} creates or updates it; it is idempotent either way.
 */
public final class AuditCollection {

    public static final String NAME = CollectionNames.AUDIT_EVENTS;
    public static final List<String> FIELDS = List.of(
            "_id", "at", "requestId", "service", "actor", "client", "action", "target", "outcome", "status");
    private static final Logger LOG = Logger.getLogger(AuditCollection.class.getName());
    private static final Document DEFINITION = MongoDefinitions.load(MongoDefinitions.AUDIT_EVENTS);

    private AuditCollection() {
    }

    public static void ensure(MongoDatabase database) {
        try {
            createOrUpdate(database);
        } catch (MongoCommandException e) {
            // MongoDB accepts "create" from an account that may only insert, so the refusal can
            // come at any step (create, collMod or createIndexes): all mean "not this account's job".
            if (e.getErrorCode() != MongoDefinitions.UNAUTHORIZED) {
                throw e;
            }
            requireExists(database);
        }
    }

    private static void createOrUpdate(MongoDatabase database) {
        Document validator = DEFINITION.get("validator", Document.class);
        try {
            database.createCollection(NAME, new CreateCollectionOptions().validationOptions(new ValidationOptions()
                    .validator(validator).validationAction(ValidationAction.ERROR).validationLevel(ValidationLevel.STRICT)));
        } catch (MongoCommandException e) {
            if (e.getErrorCode() != MongoDefinitions.NAMESPACE_EXISTS) {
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

    /** An insert-only account cannot create the collection: it must already exist. */
    private static void requireExists(MongoDatabase database) {
        List<String> visible = database.listCollectionNames().authorizedCollections(true).into(new ArrayList<>());
        if (!visible.contains(NAME)) {
            throw new IllegalStateException(NAME + " does not exist and this account may not create it;"
                    + " run deploy/scripts/mongo-accounts.sh");
        }
        LOG.info(NAME + " is managed by the deployment (deploy/mongo); this account only inserts into it.");
    }

    static List<IndexModel> indexes() {
        List<IndexModel> indexes = new ArrayList<>();
        for (Document index : DEFINITION.getList("indexes", Document.class)) {
            indexes.add(new IndexModel(index.get("key", Document.class),
                    new IndexOptions().name(index.getString("name"))));
        }
        return indexes;
    }

    static Document schema() {
        return DEFINITION.get("validator", Document.class).get("$jsonSchema", Document.class);
    }
}
