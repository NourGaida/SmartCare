package com.smartcare.iam.web;

import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.iam.persistence.IdentitySchemaInitializer;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.bson.Document;

/** {@code GET /iam/api/health} (liveness) and {@code /iam/api/health/ready} (MongoDB and users schema). */
@Path("/health")
@Produces(MediaType.APPLICATION_JSON)
public class HealthResource {

    @Inject MongoProvider mongo;
    @Inject IdentitySchemaInitializer schema;

    @GET
    public Response live() {
        return Responses.json(200, "{\"status\":\"ok\",\"service\":\"iam\"}");
    }

    @GET
    @Path("/ready")
    public Response ready() {
        boolean ok;
        try {
            mongo.database().runCommand(new Document("ping", 1));
            ok = schema.isReady() || schema.initialize();
        } catch (RuntimeException e) {
            ok = false;
        }
        return ok ? Responses.json(200, "{\"status\":\"ok\",\"service\":\"iam\"}")
                : Responses.json(503, "{\"status\":\"error\",\"service\":\"iam\"}");
    }
}
