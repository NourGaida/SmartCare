package com.smartcare.api;

import com.mongodb.MongoException;
import com.smartcare.api.ownership.AssignmentId;
import com.smartcare.api.persistence.DeviceOwnershipRepository;
import com.smartcare.api.persistence.MlPrediction;
import com.smartcare.api.persistence.MlPredictionRepository;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.persistence.SchemaNotReadyException;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Experimental ML predictions for the authenticated patient only. Predictions are keyed by an
 * opaque assignmentId; this resource derives the caller's own assignment identities from the
 * authoritative ownership of the devices they have held, so a reassigned device can never leak
 * another patient's predictions. Output is explicitly labelled experimental / shadow-mode (§15).
 */
@Path("/me/predictions")
@Produces(MediaType.APPLICATION_JSON)
public class MyPredictionsResource {

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 500;

    private final DeviceOwnershipRepository ownership;
    private final MlPredictionRepository predictions;

    protected MyPredictionsResource() {
        this.ownership = null;
        this.predictions = null;
    }

    @Inject
    public MyPredictionsResource(DeviceOwnershipRepository ownership, MlPredictionRepository predictions) {
        this.ownership = ownership;
        this.predictions = predictions;
    }

    @GET
    public Response get(@Context HttpServletRequest request, @QueryParam("limit") Integer limit) {
        Object authenticated = request.getAttribute(SecurityFilter.IDENTITY_ATTR);
        if (!(authenticated instanceof AuthenticatedIdentity session)
                || session.userId() == null || session.userId().isBlank()) {
            return error(401, "unauthorized", "Not authenticated");
        }
        if (!session.hasRole(Roles.PATIENT)) {
            return error(403, "forbidden", "Patient session required");
        }
        int capped = limit == null ? DEFAULT_LIMIT : Math.min(Math.max(limit, 1), MAX_LIMIT);
        try {
            Set<String> assignmentIds = new LinkedHashSet<>();
            for (String deviceId : ownership.findDeviceIdsForPatient(session.userId())) {
                String assignmentId = AssignmentId.of(deviceId, session.userId());
                if (assignmentId != null) {
                    assignmentIds.add(assignmentId);
                }
            }
            List<MlPrediction> found = predictions.findByAssignmentIds(assignmentIds, capped);
            var rows = Json.createArrayBuilder();
            for (MlPrediction prediction : found) {
                rows.add(toJson(prediction));
            }
            return json(200, Json.createObjectBuilder()
                    .add("experimental", true)
                    .add("mode", "shadow")
                    .add("disclaimer",
                            "Experimental anomaly scores for research only - not a clinical diagnosis.")
                    .add("predictions", rows)
                    .build());
        } catch (MongoException | SchemaNotReadyException e) {
            return error(503, "predictions_unavailable", "Prediction history is unavailable");
        }
    }

    static JsonObject toJson(MlPrediction p) {
        // Deliberately omits patientId and the opaque assignmentId.
        return Json.createObjectBuilder()
                .add("predictionId", p.predictionId())
                .add("deviceId", p.deviceId())
                .add("windowStart", p.windowStart())
                .add("windowEnd", p.windowEnd())
                .add("anomalyScore", p.anomalyScore())
                .add("threshold", p.threshold() == null ? JsonValue.NULL : Json.createValue(p.threshold()))
                .add("isAnomaly", p.isAnomaly())
                .add("modelChecksum", p.modelChecksum() == null ? JsonValue.NULL
                        : Json.createValue(p.modelChecksum()))
                .add("mode", p.mode())
                .add("clinicalAlert", p.clinicalAlert())
                .add("createdAt", p.createdAt().toString())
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
