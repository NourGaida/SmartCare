package com.smartcare.api;

import com.mongodb.MongoException;
import com.smartcare.api.audit.Audited;
import com.smartcare.api.paging.InvalidQueryException;
import com.smartcare.api.paging.PageQuery;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import com.smartcare.api.persistence.Measurement;
import com.smartcare.api.persistence.MeasurementRepository;
import com.smartcare.core.persistence.SchemaNotReadyException;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.time.Clock;
import java.util.function.Function;

@Path("/me/measurements")
@Produces(MediaType.APPLICATION_JSON)
public class PatientMeasurementsResource {

    private final MeasurementRepository measurements;
    // Package-private, not public: WELD-000075. Tests move "now" to make windows deterministic.
    Clock clock = Clock.systemUTC();

    protected PatientMeasurementsResource() { this.measurements = null; }

    @Inject
    public PatientMeasurementsResource(MeasurementRepository measurements) {
        this.measurements = measurements;
    }

    @GET
    @Audited(value = "measurements.read", self = true, allowed = false)
    public Response get(@Context HttpServletRequest request, @QueryParam("from") String from,
                        @QueryParam("to") String to, @QueryParam("limit") String limit,
                        @QueryParam("cursor") String cursor) {
        return patient(request, owner -> {
            PageQuery query = PageQuery.windowed(from, to, limit, cursor, clock);
            return json(200, PageJson.of("measurements", measurements.findPage(owner, query), query,
                    PatientMeasurementsResource::toJson).build());
        });
    }

    @GET
    @Path("/export")
    @Audited(value = "measurements.export", self = true)
    @Produces({MeasurementCsv.MEDIA_TYPE, MediaType.APPLICATION_JSON})
    public Response export(@Context HttpServletRequest request, @QueryParam("from") String from,
                           @QueryParam("to") String to) {
        return patient(request, owner ->
                MeasurementCsv.response(measurements, owner, PageQuery.windowed(from, to, null, null, clock)));
    }

    private Response patient(HttpServletRequest request, Function<String, Response> operation) {
        // Only the authentication filter supplies this property. Client query parameters
        // (patientId, userId, etc.) must never determine the owner of a /me request.
        // JAX-RS request properties are shared with servlet attributes. Injecting
        // ContainerRequestContext in a resource is not supported by WildFly/RESTEasy.
        Object authenticated = request.getAttribute(SecurityFilter.IDENTITY_ATTR);
        if (!(authenticated instanceof AuthenticatedIdentity session)
                || session.userId() == null || session.userId().isBlank()) {
            return error(401, "unauthorized", "Not authenticated");
        }
        if (!session.hasRole(Roles.PATIENT)) {
            return error(403, "forbidden", "Patient session required");
        }
        try {
            return operation.apply(session.userId());
        } catch (InvalidQueryException e) {
            return error(400, e.code(), e.getMessage());
        } catch (MongoException | SchemaNotReadyException e) {
            return error(503, "measurements_unavailable", "Measurement history is unavailable");
        }
    }

    static JsonObject toJson(Measurement measurement) {
        return Json.createObjectBuilder()
                .add("acquiredAtUtc", measurement.acquiredAt().toString())
                .add("heartRate", measurement.heartRate() == null ? JsonValue.NULL
                        : Json.createValue(measurement.heartRate()))
                .add("spo2", measurement.spo2() == null ? JsonValue.NULL
                        : Json.createValue(measurement.spo2()))
                .add("quality", measurement.quality())
                .add("reason", measurement.reason() == null ? JsonValue.NULL
                        : Json.createValue(measurement.reason()))
                .add("deviceId", measurement.deviceId())
                .add("source", measurement.source() == null ? JsonValue.NULL
                        : Json.createValue(measurement.source()))
                .build();
    }

    private static Response error(int status, String code, String message) {
        return json(status, Json.createObjectBuilder().add("error", code).add("message", message).build());
    }

    private static Response json(int status, JsonObject body) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).entity(body.toString())
                .header("Cache-Control", "no-store").build();
    }
}
