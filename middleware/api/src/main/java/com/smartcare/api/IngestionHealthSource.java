package com.smartcare.api;

import com.smartcare.api.ingestion.IngestionCounters;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.api.persistence.SchemaInitializer;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.bson.Document;

/**
 * Public ingestion health: {@code status} (MongoDB and the schema ready) and {@code connected}
 * (the MQTT receiver) only. The traffic and rejection counters are for administrators, at
 * {@link AdminIngestionResource} (TASK 04).
 */
@Path("/health/ingestion")
public class IngestionHealthSource {

    private final MongoProvider mongoProvider;
    private final SchemaInitializer schemaInitializer;
    private final IngestionCounters counters;

    protected IngestionHealthSource() {
        this.mongoProvider = null;
        this.schemaInitializer = null;
        this.counters = null;
    }

    @Inject
    public IngestionHealthSource(
            MongoProvider mongoProvider,
            SchemaInitializer schemaInitializer,
            IngestionCounters counters) {
        this.mongoProvider = mongoProvider;
        this.schemaInitializer = schemaInitializer;
        this.counters = counters;
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response health() {
        IngestionHealth health = check();
        return Response.status(health.status())
                .type(MediaType.APPLICATION_JSON)
                .entity(health.body())
                .build();
    }

    IngestionHealth check() {
        boolean databaseReady = ping() && schemaReady();
        boolean connected = counters.snapshot().connected();
        if (databaseReady) {
            return new IngestionHealth(
                    Response.Status.OK.getStatusCode(),
                    body("ok", connected));
        }
        return new IngestionHealth(
                Response.Status.SERVICE_UNAVAILABLE.getStatusCode(),
                body("error", connected));
    }

    private boolean ping() {
        try {
            mongoProvider.database().runCommand(new Document("ping", 1));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean schemaReady() {
        try {
            schemaInitializer.ensureReady();
            return schemaInitializer.isReady();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String body(String status, boolean connected) {
        return Json.createObjectBuilder().add("status", status).add("connected", connected).build().toString();
    }

    record IngestionHealth(int status, String body) {
    }
}
