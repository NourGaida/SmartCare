package com.smartcare.core.audit;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.web.RequestContext;
import org.bson.Document;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * One entry of {@code audit_events} (ADR-0015). It names who did what to which target, and the
 * HTTP status; it never holds measurement values, passwords, session IDs, cookies or tokens,
 * and the collection validator refuses any other field.
 *
 * @param status the HTTP status answered; {@link #outcome()} derives from it
 */
public record AuditEvent(String id, Instant at, String requestId, String service, String actorUserId,
                         String actorRole, String client, String action, String targetType, String targetId,
                         String targetPatientId, int status) {

    public static final String API = "api";
    public static final String IAM = "iam";
    private static final Pattern ACTION = Pattern.compile("[a-z]+(\\.[a-z]+)+");

    public AuditEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(at, "at");
        if (!RequestContext.isValidRequestId(requestId)) throw new IllegalArgumentException("requestId");
        if (!API.equals(service) && !IAM.equals(service)) throw new IllegalArgumentException("service");
        Objects.requireNonNull(client, "client");
        if (action == null || !ACTION.matcher(action).matches()) throw new IllegalArgumentException("action");
        Objects.requireNonNull(targetType, "targetType");
        if (status < 100 || status > 599) throw new IllegalArgumentException("status");
    }

    /** {@code allowed} for 1xx to 3xx, {@code denied} for 4xx (refused), {@code error} for 5xx. */
    public String outcome() {
        return status < 400 ? "allowed" : status < 500 ? "denied" : "error";
    }

    public Document toDocument() {
        return new Document("_id", id)
                .append("at", Date.from(at))
                .append("requestId", requestId)
                .append("service", service)
                .append("actor", new Document("userId", actorUserId).append("role", actorRole))
                .append("client", client)
                .append("action", action)
                .append("target", new Document("type", targetType).append("id", targetId)
                        .append("patientId", targetPatientId))
                .append("outcome", outcome())
                .append("status", status);
    }

    public static Builder builder(String service, String action) {
        return new Builder(service, action);
    }

    /** Takes the request ID and client of the current request from {@link RequestContext}. */
    public static final class Builder {
        private final String service;
        private final String action;
        private String actorUserId;
        private String actorRole;
        private String targetType = "none";
        private String targetId;
        private String targetPatientId;

        private Builder(String service, String action) {
            this.service = service;
            this.action = action;
        }

        public Builder actor(String userId, String role) {
            this.actorUserId = userId;
            this.actorRole = role;
            return this;
        }

        /** The verified session identity, or nothing when the caller is anonymous. */
        public Builder actor(Object identity) {
            return identity instanceof AuthenticatedIdentity session ? actor(session.userId(), session.role()) : this;
        }

        public Builder target(String type, String id, String patientId) {
            this.targetType = Objects.requireNonNull(type, "type");
            this.targetId = id;
            this.targetPatientId = patientId;
            return this;
        }

        public AuditEvent build(int status) {
            RequestContext.Current request = RequestContext.current()
                    .orElseGet(() -> new RequestContext.Current(UUID.randomUUID().toString(), RequestContext.UNKNOWN_CLIENT));
            return new AuditEvent(UUID.randomUUID().toString(), Instant.now().truncatedTo(ChronoUnit.MILLIS),
                    request.requestId(), service, actorUserId, actorRole, request.client(), action,
                    targetType, targetId, targetPatientId, status);
        }
    }
}
