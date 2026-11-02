package com.smartcare.api;

import com.mongodb.MongoException;
import com.smartcare.database.MongoDBService;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/health/database")
@RequestScoped
public class DatabaseHealthSource {

    @Inject
    private MongoDBService mongoDBService;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response health() {
        try {
            mongoDBService.ping();
            return response(Response.Status.OK, "ok", null);
        } catch (MongoException exception) {
            return response(
                Response.Status.SERVICE_UNAVAILABLE,
                "unavailable",
                "MongoDB is unavailable"
            );
        }
    }

    private Response response(
        Response.Status httpStatus,
        String status,
        String message
    ) {
        JsonObjectBuilder body = Json.createObjectBuilder()
            .add("status", status)
            .add("database", mongoDBService.getDatabaseName());
        if (message != null) {
            body.add("message", message);
        }
        JsonObject json = body.build();
        return Response.status(httpStatus)
            .type(MediaType.APPLICATION_JSON)
            .entity(json)
            .build();
    }
}
