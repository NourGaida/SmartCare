package com.smartcare.api.persistence;

import com.smartcare.core.persistence.SchemaNotReadyException;
import com.smartcare.core.audit.AuditCollection;
import com.smartcare.core.persistence.CollectionNames;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.api.push.PushSubscriptionRepository;

import com.mongodb.MongoCommandException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.IndexModel;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.ValidationAction;
import com.mongodb.client.model.ValidationLevel;
import com.mongodb.client.model.ValidationOptions;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.bson.Document;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Logger;

@ApplicationScoped
public class SchemaInitializer {

    private static final Logger LOG = Logger.getLogger(SchemaInitializer.class.getName());
    private static final int NAMESPACE_EXISTS = 48;
    private static final int NAMESPACE_NOT_FOUND = 26;
    private static final int INDEX_NOT_FOUND = 27;

    // API owns these collections. The users collection belongs to IAM
    // (IdentitySchemaInitializer); API reads patient names from the user_directory view only,
    // which IAM and the deployment create (UserDirectory, ADR-0017).
    public static final String MEASUREMENTS = CollectionNames.MEASUREMENTS;
    public static final String DEVICES = CollectionNames.DEVICES;
    public static final String DEVICE_OWNERSHIP = CollectionNames.DEVICE_OWNERSHIP;
    public static final String USER_DIRECTORY = CollectionNames.USER_DIRECTORY;
    public static final String ASSIGNMENTS = CollectionNames.ASSIGNMENTS;
    public static final String ML_PREDICTIONS = CollectionNames.ML_PREDICTIONS;
    public static final String ALERTS = AlertRepository.COLLECTION;

    // Paged reads sort by (time desc, _id desc). Each index below ends with _id so a page is
    // read in index order without an in-memory sort; it makes its two-field prefix redundant.
    static final String MEASUREMENT_PAGING_INDEX = "ix_patient_time_id";
    static final String ALERT_PAGING_INDEX = "ix_alert_patient_time_id";
    static final String PREDICTION_PAGING_INDEX = "ix_prediction_assignment_time_id";
    private static final String[][] REPLACED_INDEXES = {
            {MEASUREMENTS, "ix_patient_time"},
            {ALERTS, "ix_alert_patient_time"},
            {ML_PREDICTIONS, "ix_prediction_assignment_time"}};

    public static final String DUPLICATE_INDEX_NAME = "uq_device_boot_sequence";
    // The duplicate key is defined here only. Correctness relies on bootId changing
    // at every device reboot and sequence being monotonic within a boot.
    static final Document DUPLICATE_INDEX_KEYS =
            new Document("deviceId", 1).append("bootId", 1).append("sequence", 1);

    private final Supplier<MongoDatabase> databaseSupplier;
    private final AtomicBoolean ready = new AtomicBoolean(false);
    // Required by CDI to create the client proxy of this @ApplicationScoped bean.
    // Never used for real work: the proxy forwards every call to the real instance.
    protected SchemaInitializer() {
        this.databaseSupplier = null;
    }
    @Inject
    public SchemaInitializer(MongoProvider provider) {
        this(provider::database);
    }

    SchemaInitializer(MongoDatabase database) {
        this(() -> database);
    }

    SchemaInitializer(Supplier<MongoDatabase> databaseSupplier) {
        this.databaseSupplier = databaseSupplier;
    }

    public void onStart(@Observes @Initialized(ApplicationScoped.class) Object event) {
        initialize();
    }

    boolean initialize() {
        MongoDatabase database;
        try {
            database = databaseSupplier.get();
        } catch (RuntimeException e) {
            LOG.warning("Schema initialization skipped: " + e.getMessage());
            return false;
        }
        try {
            ensureCollection(database, MEASUREMENTS, measurementsValidator(), measurementsIndexes());
            ensureCollection(database, DEVICES, devicesValidator(), devicesIndexes());
            ensureCollection(database, DEVICE_OWNERSHIP, deviceOwnershipValidator(), deviceOwnershipIndexes());
            ensureCollection(database, ASSIGNMENTS, assignmentsValidator(), assignmentsIndexes());
            ensureCollection(database, ML_PREDICTIONS, mlPredictionsValidator(), mlPredictionsIndexes());
            ensureCollection(database, PushSubscriptionRepository.COLLECTION, pushSubscriptionsValidator(), List.of(
                    new IndexModel(new Document("endpoint", 1), new IndexOptions().unique(true).name("uq_push_endpoint")),
                    new IndexModel(new Document("userId", 1), new IndexOptions().name("ix_push_user"))));
            ensureIndexes(database.getCollection(ALERTS), ALERTS, alertsIndexes());
            // Both WARs write audit_events (insert only); both make sure it exists (ADR-0015).
            // In production the deployment creates it and this only checks it (ADR-0017).
            AuditCollection.ensure(database);
            for (String[] replaced : REPLACED_INDEXES) {
                dropIndexIfPresent(database.getCollection(replaced[0]), replaced[1]);
            }
            ready.set(true);
            return true;
        } catch (RuntimeException e) {
            LOG.warning("Schema initialization failed: " + e.getMessage());
            return false;
        }
    }

    public void ensureReady() {
        if (ready.get()) {
            return;
        }
        synchronized (this) {
            if (ready.get()) {
                return;
            }
            if (!initialize()) {
                throw new SchemaNotReadyException();
            }
        }
    }

    public boolean isReady() {
        return ready.get();
    }

    private static Document pushSubscriptionsValidator() {
        return new Document("bsonType", "object")
                .append("required", List.of("_id", "userId", "endpoint", "p256dh", "auth", "createdAt", "lastSuccessAt", "userAgent"))
                .append("properties", new Document("_id", new Document("bsonType", "string"))
                        .append("userId", new Document("bsonType", "string").append("minLength", 1))
                        .append("endpoint", new Document("bsonType", "string").append("maxLength", 2048))
                        .append("p256dh", new Document("bsonType", "string").append("maxLength", 87))
                        .append("auth", new Document("bsonType", "string").append("maxLength", 22))
                        .append("createdAt", new Document("bsonType", "date"))
                        .append("lastSuccessAt", new Document("bsonType", List.of("date", "null")))
                        .append("userAgent", new Document("bsonType", "string").append("maxLength", 160)));
    }

    private void ensureCollection(MongoDatabase database, String name, Document schema, List<IndexModel> indexes) {
        Document validator = new Document("$jsonSchema", schema);
        try {
            ValidationOptions validation = new ValidationOptions()
                    .validator(validator)
                    .validationAction(ValidationAction.ERROR)
                    .validationLevel(ValidationLevel.STRICT);
            database.createCollection(name, new CreateCollectionOptions().validationOptions(validation));
            LOG.info("Created collection '" + name + "' with validator");
        } catch (MongoCommandException e) {
            if (e.getErrorCode() != NAMESPACE_EXISTS) {
                throw e;
            }
            database.runCommand(new Document("collMod", name)
                    .append("validator", validator)
                    .append("validationAction", "error")
                    .append("validationLevel", "strict"));
            LOG.info("Collection '" + name + "' already exists, validator updated");
        }

        ensureIndexes(database.getCollection(name), name, indexes);
    }

    private static void ensureIndexes(MongoCollection<Document> collection, String name, List<IndexModel> indexes) {
        for (IndexModel index : indexes) {
            String indexName = collection.createIndex(index.getKeys(), index.getOptions());
            LOG.info("Ensured index '" + indexName + "' on collection '" + name + "'");
        }
    }

    private static void dropIndexIfPresent(MongoCollection<Document> collection, String indexName) {
        try {
            collection.dropIndex(indexName);
            LOG.info("Dropped index '" + indexName + "', replaced by its paging index");
        } catch (MongoCommandException e) {
            if (e.getErrorCode() != INDEX_NOT_FOUND && e.getErrorCode() != NAMESPACE_NOT_FOUND) {
                throw e;
            }
        }
    }

    private static Document measurementsValidator() {
        Document properties = new Document()
                .append("deviceId", new Document("bsonType", "string"))
                .append("bootId", new Document("bsonType", "string"))
                .append("sequence", new Document("bsonType", List.of("int", "long")).append("minimum", 1))
                .append("acquiredAt", new Document("bsonType", "date"))
                .append("receivedAt", new Document("bsonType", "date"))
                .append("heartRate", new Document("bsonType", List.of("int", "null")))
                .append("spo2", new Document("bsonType", List.of("int", "null")))
                .append("quality", new Document("bsonType", "string"))
                .append("reason", new Document("bsonType", List.of("string", "null")))
                .append("clockStatus", new Document("bsonType", "string"))
                .append("source", new Document("bsonType", List.of("string", "null")))
                .append("patientId", new Document("bsonType", List.of("string", "null")))
                .append("schemaVersion", new Document("bsonType", List.of("int", "null")))
                .append(MeasurementRepository.NOTIFICATION_PENDING, new Document("bsonType", "bool"));

        Document goodQuality = new Document("required", List.of("quality", "heartRate", "spo2"))
                .append("properties", new Document()
                        .append("quality", new Document("enum", List.of("good")))
                        .append("heartRate", new Document("bsonType", "int"))
                        .append("spo2", new Document("bsonType", "int")));
        Document notGoodQuality = new Document("required", List.of("reason"))
                .append("properties", new Document("reason",
                        new Document("bsonType", "string").append("minLength", 1)))
                .append("not", new Document("required", List.of("quality"))
                        .append("properties", new Document("quality",
                                new Document("enum", List.of("good")))));

        return new Document("bsonType", "object")
                .append("required", List.of("deviceId", "bootId", "sequence",
                        "acquiredAt", "receivedAt", "quality", "clockStatus"))
                .append("properties", properties)
                .append("anyOf", List.of(goodQuality, notGoodQuality));
    }

    private static List<IndexModel> measurementsIndexes() {
        return List.of(
                new IndexModel(DUPLICATE_INDEX_KEYS,
                        new IndexOptions().unique(true).name(DUPLICATE_INDEX_NAME)),
                new IndexModel(new Document("patientId", 1).append("acquiredAt", -1).append("_id", -1),
                        new IndexOptions().name(MEASUREMENT_PAGING_INDEX)),
                new IndexModel(new Document("receivedAt", 1).append("_id", 1), new IndexOptions()
                        .name("ix_pending_notification")
                        .partialFilterExpression(new Document(MeasurementRepository.NOTIFICATION_PENDING, true))));
    }

    private static List<IndexModel> alertsIndexes() {
        return List.of(new IndexModel(new Document("patientId", 1).append("confirmedAt", -1).append("_id", -1),
                new IndexOptions().name(ALERT_PAGING_INDEX)));
    }

    private static Document devicesValidator() {
        return new Document("bsonType", "object")
                .append("required", List.of("deviceId", "status", "enrolledAt"))
                .append("properties", new Document()
                        .append("deviceId", new Document("bsonType", "string"))
                        .append("status", new Document("bsonType", "string")
                                .append("enum", List.of("ENROLLED", "REVOKED")))
                        .append("enrolledAt", new Document("bsonType", "date"))
                        .append("revokedAt", new Document("bsonType", List.of("date", "null"))));
    }

    private static List<IndexModel> devicesIndexes() {
        return List.of(new IndexModel(new Document("deviceId", 1),
                new IndexOptions().unique(true).name("uq_device_id")));
    }

    private static Document deviceOwnershipValidator() {
        return new Document("bsonType", "object")
                .append("required", List.of("deviceId", "patientId", "validFrom"))
                .append("properties", new Document()
                        .append("deviceId", new Document("bsonType", "string"))
                        .append("patientId", new Document("bsonType", "string"))
                        .append("validFrom", new Document("bsonType", "date"))
                        .append("validTo", new Document("bsonType", List.of("date", "null"))));
    }

    private static List<IndexModel> deviceOwnershipIndexes() {
        // Partial unique index: a device has at most one open record (validTo null).
        // TODO(Task 5): overlap between closed periods cannot be blocked by an index;
        // enrollment/revocation code must check for overlapping periods.
        Document openOwnershipFilter = new Document("validTo", null);
        return List.of(
                new IndexModel(new Document("deviceId", 1).append("validFrom", -1),
                        new IndexOptions().name("ix_ownership_device_time")),
                new IndexModel(new Document("deviceId", 1),
                        new IndexOptions().unique(true)
                                .name("uq_device_open_ownership")
                                .partialFilterExpression(openOwnershipFilter)));
    }



    private static Document assignmentsValidator() {
        return new Document("bsonType", "object")
                .append("required", List.of("professionalId", "patientId", "createdAt"))
                .append("properties", new Document()
                        .append("professionalId", new Document("bsonType", "string"))
                        .append("patientId", new Document("bsonType", "string"))
                        .append("createdAt", new Document("bsonType", "date")));
    }

    private static List<IndexModel> assignmentsIndexes() {
        return List.of(
                new IndexModel(new Document("professionalId", 1).append("patientId", 1),
                        new IndexOptions().unique(true).name("uq_professional_patient")),
                new IndexModel(new Document("patientId", 1),
                        new IndexOptions().name("ix_assignment_patient")));
    }

    private static Document mlPredictionsValidator() {
        // Experimental, shadow-mode predictions. clinicalAlert must always be false so a
        // stored ML score can never be mistaken for a clinical decision (§15).
        Document properties = new Document()
                .append("predictionId", new Document("bsonType", "string"))
                .append("deviceId", new Document("bsonType", "string"))
                .append("assignmentId", new Document("bsonType", List.of("string", "null")))
                .append("windowStart", new Document("bsonType", List.of("int", "long")))
                .append("windowEnd", new Document("bsonType", List.of("int", "long")))
                .append("windowSize", new Document("bsonType", List.of("int", "long")))
                .append("anomalyScore", new Document("bsonType", List.of("double", "int", "long")))
                .append("threshold", new Document("bsonType", List.of("double", "int", "long", "null")))
                .append("isAnomaly", new Document("bsonType", "bool"))
                .append("modelChecksum", new Document("bsonType", List.of("string", "null")))
                .append("mode", new Document("bsonType", "string"))
                .append("clinicalAlert", new Document("bsonType", "bool").append("enum", List.of(false)))
                .append("createdAt", new Document("bsonType", "date"));
        return new Document("bsonType", "object")
                .append("required", List.of("predictionId", "deviceId", "anomalyScore",
                        "isAnomaly", "mode", "clinicalAlert", "createdAt"))
                .append("properties", properties);
    }

    private static List<IndexModel> mlPredictionsIndexes() {
        return List.of(
                new IndexModel(new Document("predictionId", 1),
                        new IndexOptions().unique(true).name("uq_prediction_id")),
                new IndexModel(new Document("deviceId", 1).append("createdAt", -1),
                        new IndexOptions().name("ix_prediction_device_time")),
                new IndexModel(new Document("assignmentId", 1).append("createdAt", -1).append("_id", -1),
                        new IndexOptions().name(PREDICTION_PAGING_INDEX)));
    }
}
