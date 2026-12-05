package com.smartcare.api.persistence;

import com.smartcare.core.persistence.MongoProvider;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.smartcare.api.ingestion.PredictionStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.logging.Logger;

import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Sorts.descending;

/**
 * Persists experimental ML predictions in the {@code ml_predictions} collection. Writes are
 * idempotent: the unique {@code predictionId} index collapses a redelivered prediction to a
 * single stored document.
 */
@ApplicationScoped
public class MlPredictionRepository implements PredictionStore {

    private static final Logger LOG = Logger.getLogger(MlPredictionRepository.class.getName());

    private final MongoCollection<Document> collection;
    private final SchemaInitializer schemaInitializer;

    // Required by CDI for the client proxy. Never used for real work.
    protected MlPredictionRepository() {
        this.collection = null;
        this.schemaInitializer = null;
    }

    @Inject
    public MlPredictionRepository(MongoProvider provider, SchemaInitializer schemaInitializer) {
        this(provider.database(), schemaInitializer);
    }

    MlPredictionRepository(MongoDatabase database, SchemaInitializer schemaInitializer) {
        this.collection = database.getCollection(SchemaInitializer.ML_PREDICTIONS);
        this.schemaInitializer = schemaInitializer;
    }

    @Override
    public SaveResult save(MlPrediction prediction) {
        schemaInitializer.ensureReady();
        try {
            collection.insertOne(toDocument(prediction));
            return SaveResult.SAVED;
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                throw e;
            }
            LOG.fine("Duplicate prediction ignored: " + prediction.predictionId());
            return SaveResult.DUPLICATE;
        }
    }

    public List<MlPrediction> findByDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deviceId is required");
        }
        schemaInitializer.ensureReady();
        return collection.find(eq("deviceId", deviceId))
                .sort(descending("createdAt"))
                .map(MlPredictionRepository::fromDocument)
                .into(new ArrayList<>());
    }

    /** Predictions for the given assignment identities, newest first, capped at {@code limit}. */
    public List<MlPrediction> findByAssignmentIds(Collection<String> assignmentIds, int limit) {
        if (assignmentIds == null || assignmentIds.isEmpty()) {
            return List.of();
        }
        schemaInitializer.ensureReady();
        return collection.find(in("assignmentId", assignmentIds))
                .sort(descending("createdAt"))
                .limit(Math.max(1, limit))
                .map(MlPredictionRepository::fromDocument)
                .into(new ArrayList<>());
    }

    public long countAll() {
        return collection.countDocuments();
    }

    static Document toDocument(MlPrediction p) {
        return new Document("predictionId", p.predictionId())
                .append("deviceId", p.deviceId())
                .append("assignmentId", p.assignmentId())
                .append("windowStart", p.windowStart())
                .append("windowEnd", p.windowEnd())
                .append("windowSize", p.windowSize())
                .append("anomalyScore", p.anomalyScore())
                .append("threshold", p.threshold())
                .append("isAnomaly", p.isAnomaly())
                .append("modelChecksum", p.modelChecksum())
                .append("mode", p.mode())
                .append("clinicalAlert", p.clinicalAlert())
                .append("createdAt", Date.from(p.createdAt()));
    }

    static MlPrediction fromDocument(Document d) {
        Number threshold = (Number) d.get("threshold");
        return new MlPrediction(
                d.getString("predictionId"),
                d.getString("deviceId"),
                d.getString("assignmentId"),
                ((Number) d.get("windowStart")).longValue(),
                ((Number) d.get("windowEnd")).longValue(),
                ((Number) d.get("windowSize")).intValue(),
                ((Number) d.get("anomalyScore")).doubleValue(),
                threshold == null ? null : threshold.doubleValue(),
                d.getBoolean("isAnomaly"),
                d.getString("modelChecksum"),
                d.getString("mode"),
                d.getBoolean("clinicalAlert"),
                ((Date) d.get("createdAt")).toInstant());
    }
}
