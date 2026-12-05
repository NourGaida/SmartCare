package com.smartcare.api.audit;

import com.mongodb.client.MongoDatabase;
import com.smartcare.core.audit.AuditEvent;
import com.smartcare.core.audit.AuditWriter;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.servlet.http.HttpServletRequest;

import java.util.function.UnaryOperator;

/**
 * The API's audit trail (ADR-0015): the only API code that writes {@code audit_events}, insert
 * only. Reads and refusals are written by {@link AuditFilter} after the response and never fail
 * the request; state changes are written by the resource before the change, through
 * {@link #require(HttpServletRequest, AuditEvent)}, and fail with 503 when the write fails.
 */
@ApplicationScoped
public class AuditTrail extends AuditWriter {

    /** Request property: the status that a write-ahead event already recorded for this request. */
    public static final String RECORDED = "smartcare.audit.recorded";

    protected AuditTrail() {
        super();
    }

    @Inject
    public AuditTrail(MongoProvider provider) {
        super(provider::database);
    }

    public AuditTrail(MongoDatabase database) {
        super(() -> database);
    }

    /**
     * Writes the event of a state change before the change. {@link AuditFilter} adds no second
     * event unless the request ends with another status.
     */
    public void require(HttpServletRequest request, AuditEvent event) {
        require(event);
        request.setAttribute(RECORDED, event.status());
    }

    /** The event of one call to an {@link Audited} resource method. */
    public static AuditEvent event(Audited audited, Object identity, UnaryOperator<String> pathParameter, int status) {
        String patientId;
        String id;
        if (audited.self()) {
            patientId = identity instanceof AuthenticatedIdentity caller && Roles.PATIENT.equals(caller.role())
                    ? caller.userId() : null;
            id = patientId;
        } else {
            patientId = pathParameter.apply("patientId");
            id = audited.id().isEmpty() ? null : pathParameter.apply(audited.id());
        }
        return AuditEvent.builder(AuditEvent.API, audited.value()).actor(identity)
                .target(audited.target(), id, patientId).build(status);
    }
}
