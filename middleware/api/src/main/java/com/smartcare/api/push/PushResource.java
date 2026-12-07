package com.smartcare.api.push;

import com.mongodb.MongoException;
import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.audit.Audited;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.audit.AuditEvent;
import com.smartcare.core.audit.AuditUnavailableException;
import com.smartcare.core.persistence.SchemaNotReadyException;
import com.smartcare.core.security.AuthenticatedIdentity;
import jakarta.inject.Inject;
import jakarta.json.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.io.StringReader;
import java.util.UUID;
import java.util.function.Function;

@Path("/")
@Produces(MediaType.APPLICATION_JSON)
public class PushResource {
    private final PushConfig config;
    private final PushSubscriptionRepository subscriptions;
    private final AuditTrail audit;
    protected PushResource() { this(null, null, null); }
    @Inject public PushResource(PushConfig config, PushSubscriptionRepository subscriptions, AuditTrail audit) {
        this.config = config; this.subscriptions = subscriptions; this.audit = audit;
    }

    @GET @Path("push/public-key")
    public Response publicKey(@Context HttpServletRequest request) {
        return authorized(request, identity -> json(200, Json.createObjectBuilder().add("publicKey", config.publicKey()).build()));
    }

    @GET @Path("me/push-subscriptions")
    public Response list(@Context HttpServletRequest request) {
        return authorized(request, identity -> {
            JsonArrayBuilder rows = Json.createArrayBuilder();
            subscriptions.list(identity.userId()).forEach(row -> rows.add(metadata(row)));
            return json(200, Json.createObjectBuilder().add("subscriptions", rows).build());
        });
    }

    @POST @Path("me/push-subscriptions") @Consumes(MediaType.APPLICATION_JSON)
    @Audited(value = "push.subscribe", target = "push-subscription", id = "")
    public Response subscribe(@Context HttpServletRequest request, @HeaderParam("User-Agent") String userAgent, String body) {
        return authorized(request, identity -> {
            if (body == null || body.length() > 4096) return error(400, "invalid_request");
            JsonObject input;
            try (var reader = Json.createReader(new StringReader(body))) { input = reader.readObject(); }
            String endpoint = config.endpoint(input.getString("endpoint")).toString();
            JsonObject keys = input.getJsonObject("keys");
            String publicKey = keys.getString("p256dh"), auth = keys.getString("auth");
            WebPushCrypto.publicKey(WebPushCrypto.decode(publicKey, 65));
            WebPushCrypto.decode(auth, 16);
            var row = subscriptions.subscribe(identity.userId(), endpoint, publicKey, auth, userAgent,
                    id -> writeAhead(request, identity, "push.subscribe", id, 200));
            return json(200, metadata(row));
        });
    }

    @DELETE @Path("me/push-subscriptions/{id}")
    @Audited(value = "push.unsubscribe", target = "push-subscription", id = "")
    public Response unsubscribe(@Context HttpServletRequest request, @PathParam("id") String id) {
        return authorized(request, identity -> {
            if (!validId(id)) return error(404, "not_found");
            if (!subscriptions.unsubscribe(identity.userId(), id,
                    target -> writeAhead(request, identity, "push.unsubscribe", target, 204))) return error(404, "not_found");
            return Response.noContent().header("Cache-Control", "no-store").build();
        });
    }

    private void writeAhead(HttpServletRequest request, AuthenticatedIdentity identity, String action, String id, int status) {
        audit.require(request, AuditEvent.builder(AuditEvent.API, action).actor(identity)
                .target("push-subscription", id, null).build(status));
    }

    private Response authorized(HttpServletRequest request, Function<AuthenticatedIdentity, Response> operation) {
        if (!(request.getAttribute(SecurityFilter.IDENTITY_ATTR) instanceof AuthenticatedIdentity identity)
                || identity.userId() == null || identity.userId().isBlank()) return error(401, "unauthorized");
        if (!config.enabled()) return error(404, "not_found");
        try { return operation.apply(identity); }
        catch (PushSubscriptionRepository.LimitException limit) { return error(409, "subscription_limit"); }
        catch (AuditUnavailableException unavailable) { return error(503, "audit_unavailable"); }
        catch (MongoException | SchemaNotReadyException unavailable) { return error(503, "push_unavailable"); }
        catch (JsonException | IllegalArgumentException | ClassCastException | NullPointerException invalid) {
            return error(400, "invalid_request");
        }
    }

    private static boolean validId(String id) {
        try { return UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException | NullPointerException invalid) { return false; }
    }
    private static JsonObject metadata(PushSubscriptionRepository.Metadata row) {
        JsonObjectBuilder result = Json.createObjectBuilder().add("id", row.id()).add("createdAt", row.createdAt().toString());
        if (row.lastSuccessAt() == null) result.addNull("lastSuccessAt");
        else result.add("lastSuccessAt", row.lastSuccessAt().toString());
        return result.build();
    }
    private static Response error(int status, String code) {
        return json(status, Json.createObjectBuilder().add("error", code).build());
    }
    private static Response json(int status, JsonObject body) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).header("Cache-Control", "no-store")
                .entity(body.toString()).build();
    }
}
