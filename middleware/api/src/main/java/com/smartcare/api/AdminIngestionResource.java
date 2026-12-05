package com.smartcare.api;

import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.ingestion.IngestionCounters;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * The ingestion counters and the audit write failures of this API deployment, for the
 * {@code ADMIN} role only (TASK 04): they describe traffic and rejections, which anonymous callers
 * have no need to see. The public {@code /health/ingestion} keeps {@code status} and {@code connected}.
 */
@Path("/admin/ingestion")
public class AdminIngestionResource {

    private final IngestionCounters counters;
    private final AuditTrail audit;

    protected AdminIngestionResource() {
        this.counters = null;
        this.audit = null;
    }

    @Inject
    public AdminIngestionResource(IngestionCounters counters, AuditTrail audit) {
        this.counters = counters;
        this.audit = audit;
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response counters(@Context HttpServletRequest request) {
        if (!(request.getAttribute(SecurityFilter.IDENTITY_ATTR) instanceof AuthenticatedIdentity session)
                || session.userId() == null || session.userId().isBlank()) {
            return json(401, error("unauthorized", "Not authenticated."));
        }
        if (!session.hasRole(Roles.ADMIN)) {
            return json(403, error("forbidden", "Access denied."));
        }
        return json(200, body(counters.snapshot(), audit.failures()));
    }

    static String body(IngestionCounters.Snapshot snapshot, long auditWriteFailures) {
        JsonObjectBuilder reasons = Json.createObjectBuilder();
        snapshot.rejectedByReason().forEach(reasons::add);
        JsonObjectBuilder body = Json.createObjectBuilder()
                .add("connected", snapshot.connected())
                .add("received", snapshot.received())
                .add("saved", snapshot.saved())
                .add("duplicate", snapshot.duplicate())
                .add("rejected", snapshot.rejected())
                .add("storeFailed", snapshot.storeFailed())
                .add("unowned", snapshot.unowned())
                .add("ownershipConflict", snapshot.ownershipConflict())
                .add("outOfOrder", snapshot.outOfOrder())
                .add("rejectedByReason", reasons.build())
                .add("auditWriteFailures", auditWriteFailures);
        if (snapshot.lastRejectionReason() == null) {
            body.addNull("lastRejectionReason");
        } else {
            body.add("lastRejectionReason", snapshot.lastRejectionReason());
        }
        if (snapshot.lastMessageAt() == null) {
            body.addNull("lastMessageAt");
        } else {
            body.add("lastMessageAt", snapshot.lastMessageAt().toString());
        }
        return body.build().toString();
    }

    private static String error(String code, String message) {
        return Json.createObjectBuilder().add("error", code).add("message", message).build().toString();
    }

    private static Response json(int status, String body) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).entity(body)
                .header("Cache-Control", "no-store").build();
    }
}
