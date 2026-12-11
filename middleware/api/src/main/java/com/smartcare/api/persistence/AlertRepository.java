package com.smartcare.api.persistence;

import com.smartcare.core.persistence.MongoProvider;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.UpdateOptions;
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

import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Sorts.*;
import static com.mongodb.client.model.Updates.*;

/** Alert episodes. Its indexes are created by {@link SchemaInitializer}. */
@ApplicationScoped
public class AlertRepository {
    public static final String COLLECTION = "alerts";
    static final String TIME = "confirmedAt";
    private final MongoCollection<Document> alerts;

    protected AlertRepository() { this.alerts = null; }

    @Inject
    public AlertRepository(MongoProvider provider) { this(provider.database()); }

    public AlertRepository(MongoDatabase database) {
        alerts = database.getCollection(COLLECTION);
    }

    /** The alert as stored for this patient, without changing it. */
    public Optional<Document> find(String patientId, String alertId) {
        return Optional.ofNullable(alerts.find(and(eq("_id", alertId), eq("patientId", patientId))).first());
    }

    /** Internal dispatch only; browser reads must continue to use patient-scoped queries. */
    public Optional<Document> findById(String alertId) {
        return Optional.ofNullable(alerts.find(eq("_id", alertId)).first());
    }

    public boolean confirm(String eventId, String anomalyType, Measurement measurement, Instant startedAt) {
        var fields = new Document("patientId", measurement.patientId())
                .append("deviceId", measurement.deviceId())
                .append("bootId", measurement.bootId())
                .append("confirmedSequence", measurement.sequence())
                .append("confirmedAt", Date.from(measurement.acquiredAt()))
                .append("anomalyType", anomalyType)
                .append("source", "rule-detector");
        if (startedAt != null) fields.append("startedAt", Date.from(startedAt));
        return alerts.updateOne(eq("_id", eventId), new Document("$setOnInsert", fields), new UpdateOptions().upsert(true))
                .getUpsertedId() != null;
    }

    public void resolve(String anomalyType, Measurement measurement) {
        var scope = and(eq("patientId", measurement.patientId()), eq("deviceId", measurement.deviceId()),
                eq("bootId", measurement.bootId()), eq("anomalyType", anomalyType),
                lt("confirmedSequence", measurement.sequence()));
        // A replay must still target the same alert, even if it is already resolved.
        Document latest = alerts.find(scope).sort(descending("confirmedSequence")).first();
        if (latest != null) {
            alerts.updateOne(and(eq("_id", latest.getString("_id")), eq("resolvedAt", null)),
                    set("resolvedAt", Date.from(measurement.acquiredAt())));
        }
    }

    /**
     * The one definition of an open alert: not yet acknowledged or not yet resolved. The
     * {@code status=open} list and both patient-card counts use it, so they cannot disagree.
     */
    public static Bson openCondition() {
        return or(eq("acknowledgedAt", null), eq("resolvedAt", null));
    }

    /**
     * One page of a patient's alerts, newest first, read in the order of
     * {@code ix_alert_patient_time_id}. {@code openOnly} ignores time: every open alert is
     * listed, however old. Otherwise the query's window applies when it has one.
     */
    public Page<Document> page(String patientId, boolean openOnly, PageQuery query) {
        if (patientId == null || patientId.isBlank()) {
            throw new IllegalArgumentException("patientId is required");
        }
        List<Bson> filters = new ArrayList<>(List.of(eq("patientId", patientId)));
        if (openOnly) {
            filters.add(openCondition());
        } else if (query.hasWindow()) {
            filters.add(gte(TIME, Date.from(query.from())));
            filters.add(lt(TIME, Date.from(query.to())));
        }
        if (query.cursor() != null) {
            filters.add(query.cursor().olderThan(TIME));
        }
        List<Document> documents = alerts.find(and(filters)).sort(descending(TIME, "_id"))
                .limit(query.limit() + 1).into(new ArrayList<>());
        return Page.of(documents, query.limit(), TIME, document -> document);
    }

    /** Number of alerts that {@code status=open} lists for this patient. */
    public long countOpen(String patientId) {
        return alerts.countDocuments(and(eq("patientId", patientId), openCondition()));
    }

    public Optional<Document> acknowledge(String patientId, String alertId, String professionalId, String note) {
        var scope = and(eq("_id", alertId), eq("patientId", patientId));
        Document row = alerts.findOneAndUpdate(and(scope, eq("acknowledgedAt", null)),
                combine(set("acknowledgedAt", Date.from(Instant.now())), set("acknowledgedBy", professionalId),
                        set("note", note)), new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return Optional.ofNullable(row == null ? alerts.find(scope).first() : row);
    }
}
