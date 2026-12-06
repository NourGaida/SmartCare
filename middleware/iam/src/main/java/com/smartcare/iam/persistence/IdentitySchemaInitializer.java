package com.smartcare.iam.persistence;

import com.mongodb.MongoCommandException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.ValidationAction;
import com.mongodb.client.model.ValidationLevel;
import com.mongodb.client.model.ValidationOptions;
import com.smartcare.core.audit.AuditCollection;
import com.smartcare.core.persistence.CollectionNames;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.persistence.UserDirectory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.bson.Document;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * IAM owns the users collection: its validator and unique indexes are created here only, with
 * the read-only user_directory view the API reads instead of users.
 */
@ApplicationScoped
public class IdentitySchemaInitializer {

    private static final Logger LOG = Logger.getLogger(IdentitySchemaInitializer.class.getName());
    private static final int NAMESPACE_EXISTS = 48;

    private final Supplier<MongoDatabase> databaseSupplier;
    private final AtomicBoolean ready = new AtomicBoolean(false);

    protected IdentitySchemaInitializer() {
        this.databaseSupplier = null;
    }

    @Inject
    public IdentitySchemaInitializer(MongoProvider provider) {
        this.databaseSupplier = provider::database;
    }

    public IdentitySchemaInitializer(MongoDatabase database) {
        this.databaseSupplier = () -> database;
    }

    public void onStart(@Observes @Initialized(ApplicationScoped.class) Object event) {
        initialize();
    }

    public synchronized boolean initialize() {
        if (ready.get()) return true;
        try {
            MongoDatabase database = databaseSupplier.get();
            Document validator = new Document("$jsonSchema", usersValidator());
            try {
                database.createCollection(CollectionNames.USERS, new CreateCollectionOptions().validationOptions(
                        new ValidationOptions().validator(validator)
                                .validationAction(ValidationAction.ERROR)
                                .validationLevel(ValidationLevel.STRICT)));
            } catch (MongoCommandException e) {
                if (e.getErrorCode() != NAMESPACE_EXISTS) throw e;
                database.runCommand(new Document("collMod", CollectionNames.USERS)
                        .append("validator", validator)
                        .append("validationAction", "error")
                        .append("validationLevel", "strict"));
            }
            MongoCollection<Document> users = database.getCollection(CollectionNames.USERS);
            users.createIndex(new Document("userId", 1), new IndexOptions().unique(true).name("uq_user_id"));
            users.createIndex(new Document("email", 1), new IndexOptions().unique(true).name("uq_user_email"));
            // The API reads names and roles from this view, never from users (ADR-0017).
            UserDirectory.ensure(database);
            // Both WARs write audit_events (insert only); both make sure it exists (ADR-0015).
            // In production the deployment creates it and this only checks it (ADR-0017).
            AuditCollection.ensure(database);
            ready.set(true);
            return true;
        } catch (RuntimeException e) {
            LOG.warning("Identity schema initialization failed: " + e.getClass().getSimpleName());
            return false;
        }
    }

    public boolean isReady() {
        return ready.get();
    }

    static Document usersValidator() {
        return new Document("bsonType", "object")
                .append("required", List.of("userId", "email", "passwordHash", "role", "active", "createdAt"))
                .append("properties", new Document()
                        .append("userId", new Document("bsonType", "string"))
                        .append("email", new Document("bsonType", "string"))
                        .append("passwordHash", new Document("bsonType", "string"))
                        .append("role", new Document("bsonType", "string")
                                .append("enum", List.of("PATIENT", "PROFESSIONAL", "ADMIN")))
                        .append("active", new Document("bsonType", "bool"))
                        .append("createdAt", new Document("bsonType", "date")));
    }
}
