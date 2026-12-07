package com.smartcare.api.persistence;

import com.smartcare.core.persistence.MongoProvider;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.smartcare.api.ingestion.IngestionCounters;
import com.smartcare.api.ingestion.MeasurementStore;
import com.smartcare.api.ownership.OwnershipResolution;
import com.smartcare.api.ownership.OwnershipResolver;
import com.smartcare.api.paging.Cursor;
import com.smartcare.api.paging.Page;
import com.smartcare.api.paging.PageQuery;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;
import org.bson.conversions.Bson;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.gt;
import static com.mongodb.client.model.Filters.gte;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Sorts.ascending;
import static com.mongodb.client.model.Sorts.descending;
import static com.mongodb.client.model.Updates.unset;

@ApplicationScoped
public class MeasurementRepository implements MeasurementStore {

    private static final Logger LOG = Logger.getLogger(MeasurementRepository.class.getName());
    static final String TIME = "acquiredAt";
    static final String NOTIFICATION_PENDING = "notificationPending";

    private final MongoCollection<Document> collection;
    private final SchemaInitializer schemaInitializer;
    private final OwnershipResolver ownershipResolver;
    private final IngestionCounters counters;
    private final AtomicLong duplicatesRejected = new AtomicLong();
    // Required by CDI for the client proxy. Never used for real work.
    protected MeasurementRepository() {
        this.collection = null;
        this.schemaInitializer = null;
        this.ownershipResolver = null;
        this.counters = null;
    }
    @Inject
    public MeasurementRepository(MongoProvider provider, SchemaInitializer schemaInitializer,
            OwnershipResolver ownershipResolver, IngestionCounters counters) {
        this(provider.database(), schemaInitializer, ownershipResolver, counters);
    }

    MeasurementRepository(MongoDatabase database, SchemaInitializer schemaInitializer) {
        this(database, schemaInitializer, null, null);
    }

    MeasurementRepository(MongoDatabase database, SchemaInitializer schemaInitializer,
            OwnershipResolver ownershipResolver) {
        this(database, schemaInitializer, ownershipResolver, null);
    }

    MeasurementRepository(MongoDatabase database, SchemaInitializer schemaInitializer,
            OwnershipResolver ownershipResolver, IngestionCounters counters) {
        this.collection = database.getCollection(SchemaInitializer.MEASUREMENTS);
        this.schemaInitializer = schemaInitializer;
        this.ownershipResolver = ownershipResolver;
        this.counters = counters;
    }

    @Override
    public SaveResult save(Measurement measurement) {
        return insert(measurement, false);
    }

    @Override
    public SaveResult saveForNotification(Measurement measurement) {
        return insert(measurement, true);
    }

    private SaveResult insert(Measurement measurement, boolean notify) {
        schemaInitializer.ensureReady();
        Measurement toStore = resolveOwnership(measurement);
        Document document = MeasurementMapper.toDocument(toStore);
        // The MQTT callback serializes raw measurements. Store the notification marker
        // in the same document and suppress late sequences, including after a restart.
        if (notify && collection.find(and(eq("deviceId", toStore.deviceId()), eq("bootId", toStore.bootId()),
                gt("sequence", toStore.sequence()))).projection(new Document("_id", 1)).first() == null) {
            document.append(NOTIFICATION_PENDING, true);
        }
        try {
            collection.insertOne(document);
            return SaveResult.SAVED;
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                throw e;
            }
            duplicatesRejected.incrementAndGet();
            LOG.fine("Duplicate measurement rejected");
            return SaveResult.DUPLICATE;
        }
    }

    @Override
    public List<Measurement> pendingNotifications(int limit) {
        schemaInitializer.ensureReady();
        return collection.find(eq(NOTIFICATION_PENDING, true)).sort(ascending("receivedAt", "_id"))
                .limit(limit).map(MeasurementMapper::fromDocument).into(new ArrayList<>());
    }

    @Override
    public void notificationDelivered(Measurement measurement) {
        collection.updateOne(keyFilter(measurement.deviceId(), measurement.bootId(), measurement.sequence()),
                unset(NOTIFICATION_PENDING));
    }

    private Measurement resolveOwnership(Measurement measurement) {
        if (ownershipResolver == null) {
            return measurement;
        }
        OwnershipResolution resolution = ownershipResolver.resolve(measurement);
        if (resolution.unowned() && counters != null) {
            counters.unowned();
        }
        if (resolution.conflict() && counters != null) {
            counters.ownershipConflict();
        }
        String patientId = resolution.patientId().orElse(null);
        if (patientId == null ? measurement.patientId() == null : patientId.equals(measurement.patientId())) {
            return measurement;
        }
        return new Measurement(
                measurement.deviceId(),
                measurement.bootId(),
                measurement.sequence(),
                measurement.acquiredAt(),
                measurement.receivedAt(),
                measurement.heartRate(),
                measurement.spo2(),
                measurement.quality(),
                measurement.reason(),
                measurement.clockStatus(),
                measurement.source(),
                patientId,
                measurement.schemaVersion());
    }

    public Optional<Measurement> findByKey(String deviceId, String bootId, long sequence) {
        Document document = collection.find(keyFilter(deviceId, bootId, sequence)).first();
        return Optional.ofNullable(document).map(MeasurementMapper::fromDocument);
    }

    @Override
    public Optional<String> storedPatientId(String deviceId, String bootId, long sequence) {
        // Read back the owner that was resolved and persisted for this exact measurement,
        // so the assignment identity in the notification matches what was stored.
        return findByKey(deviceId, bootId, sequence).map(Measurement::patientId);
    }

    /**
     * One page of a patient's measurements in {@code [from, to)}, newest first, read in the
     * order of {@code ix_patient_time_id}: at most {@code limit + 1} documents are loaded.
     * Ownership is fixed at ingestion time, including when a device is later reassigned.
     */
    public Page<Measurement> findPage(String patientId, PageQuery query) {
        List<Bson> filters = windowFilters(patientId, query.from(), query.to());
        if (query.cursor() != null) {
            filters.add(query.cursor().olderThan(TIME));
        }
        schemaInitializer.ensureReady();
        List<Document> documents = collection.find(and(filters))
                .sort(descending(TIME, "_id"))
                .limit(query.limit() + 1)
                .into(new ArrayList<>());
        return Page.of(documents, query.limit(), TIME, MeasurementMapper::fromDocument);
    }

    /** One page of an export: oldest first in {@code [from, to)}, after {@code after} when given. */
    public Page<Measurement> exportPage(String patientId, Instant from, Instant to, Cursor after, int size) {
        List<Bson> filters = windowFilters(patientId, from, to);
        if (after != null) {
            filters.add(after.newerThan(TIME));
        }
        schemaInitializer.ensureReady();
        List<Document> documents = collection.find(and(filters))
                .sort(ascending(TIME, "_id"))
                .limit(size + 1)
                .into(new ArrayList<>());
        return Page.of(documents, size, TIME, MeasurementMapper::fromDocument);
    }

    // Never query with a null owner: MongoDB would also match unowned measurements.
    private static List<Bson> windowFilters(String patientId, Instant from, Instant to) {
        if (patientId == null || patientId.isBlank()) {
            throw new IllegalArgumentException("patientId is required");
        }
        return new ArrayList<>(List.of(eq("patientId", patientId),
                gte(TIME, Date.from(from)), lt(TIME, Date.from(to))));
    }

    public Optional<Measurement> findLatestForPatient(String patientId) {
        Document document = collection.find(eq("patientId", patientId))
                .sort(descending("acquiredAt")).first();
        return Optional.ofNullable(document).map(MeasurementMapper::fromDocument);
    }

    public List<Measurement> findForRun(String patientId, String deviceId, String bootId) {
        return collection.find(and(eq("patientId", patientId), eq("deviceId", deviceId), eq("bootId", bootId)))
                .sort(ascending("sequence")).map(MeasurementMapper::fromDocument).into(new ArrayList<>());
    }

    public long countByDevice(String deviceId) {
        return collection.countDocuments(eq("deviceId", deviceId));
    }

    public long duplicatesRejected() {
        return duplicatesRejected.get();
    }

    private static Bson keyFilter(String deviceId, String bootId, long sequence) {
        return and(eq("deviceId", deviceId), eq("bootId", bootId), eq("sequence", sequence));
    }
}
