package com.smartcare.core.audit;

import com.mongodb.client.MongoDatabase;
import org.bson.Document;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Writes {@link AuditEvent}s (ADR-0015). Each WAR has one {@code AuditTrail} bean built on this
 * class, and it is the only code that touches {@code audit_events}: it inserts, and nothing in
 * the code updates or deletes an event. Writes are synchronous.
 */
public class AuditWriter {

    private static final Logger LOG = Logger.getLogger(AuditWriter.class.getName());

    private final Supplier<MongoDatabase> database;
    private final AtomicLong failures = new AtomicLong();

    /** Required by CDI to proxy the WAR beans built on this class; never used for real work. */
    protected AuditWriter() {
        this.database = null;
    }

    public AuditWriter(Supplier<MongoDatabase> database) {
        this.database = database;
    }

    /**
     * Reads and refusals: a failed write never fails the request. It is counted in
     * {@link #failures()} and logged.
     */
    public void record(AuditEvent event) {
        try {
            insert(event, !"allowed".equals(event.outcome()));
        } catch (RuntimeException e) {
            failed(event, e);
        }
    }

    /**
     * State changes, written before the change: a failed write throws, and the caller answers
     * 503 without changing anything.
     */
    public void require(AuditEvent event) {
        try {
            insert(event, true);
        } catch (RuntimeException e) {
            failed(event, e);
            throw new AuditUnavailableException(e);
        }
    }

    /** Failed writes since this deployment started. */
    public long failures() {
        return failures.get();
    }

    private void insert(AuditEvent event, boolean log) {
        Document document = event.toDocument();
        database.get().getCollection(AuditCollection.NAME).insertOne(document);
        // INFO only for state changes and refusals; the thread name carries the request ID.
        if (log) {
            LOG.info("Audit " + describe(event));
        }
    }

    private void failed(AuditEvent event, RuntimeException error) {
        long total = failures.incrementAndGet();
        LOG.warning("Audit write failed (" + error.getClass().getSimpleName() + ", " + total
                + " since start): " + describe(event));
    }

    private static String describe(AuditEvent event) {
        return event.service() + " " + event.action() + " " + event.outcome() + " " + event.status()
                + " actor=" + event.actorUserId() + " target=" + event.targetType() + ":" + event.targetId();
    }
}
