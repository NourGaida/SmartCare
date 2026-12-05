package com.smartcare.api;

import com.mongodb.MongoException;
import com.smartcare.api.audit.AuditTrail;
import com.smartcare.api.audit.Audited;
import com.smartcare.core.audit.AuditEvent;
import com.smartcare.core.audit.AuditUnavailableException;
import com.smartcare.api.paging.InvalidQueryException;
import com.smartcare.api.paging.PageQuery;
import com.smartcare.api.security.SecurityFilter;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import com.smartcare.api.persistence.AlertRepository;
import com.smartcare.api.persistence.CareRepository;
import com.smartcare.api.persistence.Measurement;
import com.smartcare.api.persistence.MeasurementRepository;
import com.smartcare.core.persistence.SchemaNotReadyException;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.bson.Document;

import java.io.IOException;
import java.io.StringReader;
import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.function.Function;

@Path("/")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class CareResource {
    static final String ACKNOWLEDGE = "alert.acknowledge";
    static final String START_SIMULATION = "simulation.start";

    private final CareRepository care;
    private final MeasurementRepository measurements;
    private final AlertRepository alerts;
    private final SimulationService simulations;
    private final AuditTrail audit;
    // Package-private, not public: WELD-000075. Tests move "now" to make windows deterministic.
    Clock clock = Clock.systemUTC();

    protected CareResource() { this(null, null, null, null, null); }

    @Inject
    public CareResource(CareRepository care, MeasurementRepository measurements,
                        AlertRepository alerts, SimulationService simulations, AuditTrail audit) {
        this.care = care;
        this.measurements = measurements;
        this.alerts = alerts;
        this.simulations = simulations;
        this.audit = audit;
    }

    @GET
    @Path("patients")
    @Audited(value = "patients.list", target = "patients", id = "")
    public Response patients(@Context HttpServletRequest request) {
        return authorized(request, Roles.PROFESSIONAL, session -> {
            var patients = Json.createArrayBuilder();
            care.assignedPatients(session.userId()).forEach(patient -> patients.add(patientSummary(patient)));
            return ok(Json.createObjectBuilder().add("patients", patients));
        });
    }

    @GET
    @Path("patients/{patientId}/measurements")
    @Audited("measurements.read")
    public Response patientMeasurements(@Context HttpServletRequest request, @PathParam("patientId") String patientId,
                                        @QueryParam("from") String from, @QueryParam("to") String to,
                                        @QueryParam("limit") String limit, @QueryParam("cursor") String cursor) {
        return assigned(request, patientId, session -> {
            PageQuery query = PageQuery.windowed(from, to, limit, cursor, clock);
            return ok(PageJson.of("measurements", measurements.findPage(patientId, query), query,
                    PatientMeasurementsResource::toJson));
        });
    }

    @GET
    @Path("patients/{patientId}/measurements/export")
    @Audited("measurements.export")
    @Produces({MeasurementCsv.MEDIA_TYPE, MediaType.APPLICATION_JSON})
    public Response exportPatientMeasurements(@Context HttpServletRequest request, @PathParam("patientId") String patientId,
                                              @QueryParam("from") String from, @QueryParam("to") String to) {
        return assigned(request, patientId, session ->
                MeasurementCsv.response(measurements, patientId, PageQuery.windowed(from, to, null, null, clock)));
    }

    @GET
    @Path("patients/{patientId}/alerts")
    @Audited("alerts.read")
    public Response patientAlerts(@Context HttpServletRequest request, @PathParam("patientId") String patientId,
                                  @QueryParam("status") String status, @QueryParam("from") String from,
                                  @QueryParam("to") String to, @QueryParam("limit") String limit,
                                  @QueryParam("cursor") String cursor) {
        return assigned(request, patientId, session ->
                alertList(patientId, true, status, PageQuery.optionalWindow(from, to, limit, cursor, clock)));
    }

    @GET
    @Path("me/alerts")
    @Audited(value = "alerts.read", self = true, allowed = false)
    public Response myAlerts(@Context HttpServletRequest request, @QueryParam("status") String status,
                             @QueryParam("from") String from, @QueryParam("to") String to,
                             @QueryParam("limit") String limit, @QueryParam("cursor") String cursor) {
        return authorized(request, Roles.PATIENT, session ->
                alertList(session.userId(), false, status, PageQuery.optionalWindow(from, to, limit, cursor, clock)));
    }

    @GET
    @Path("me/latest-simulation")
    @Audited(value = "simulation.read", self = true, allowed = false)
    public Response myLatestSimulation(@Context HttpServletRequest request) {
        return authorized(request, Roles.PATIENT, session -> latestSimulation(session.userId(), null));
    }

    @GET
    @Path("patients/{patientId}/latest-simulation")
    @Audited("simulation.read")
    public Response patientLatestSimulation(@Context HttpServletRequest request, @PathParam("patientId") String patientId,
                                            @QueryParam("deviceId") String deviceId) {
        return assigned(request, patientId, session -> latestSimulation(patientId, deviceId));
    }

    @GET
    @Path("me/devices")
    @Audited(value = "devices.read", self = true, allowed = false)
    public Response myDevices(@Context HttpServletRequest request) {
        return authorized(request, Roles.PATIENT, session ->
                ok(Json.createObjectBuilder().add("devices", devices(session.userId(), false))));
    }

    @POST
    @Path("patients/{patientId}/alerts/{alertId}/acknowledgements")
    @Audited(value = ACKNOWLEDGE, target = "alert", id = "alertId")
    public Response acknowledge(@Context HttpServletRequest request, @PathParam("patientId") String patientId,
                                @PathParam("alertId") String alertId, String body) {
        return assigned(request, patientId, session -> {
            String note = read(body).getString("note", "").strip();
            if (note.isEmpty() || note.length() > 500) {
                return error(400, "invalid_note", "Enter an acknowledgement note of 1 to 500 characters.");
            }
            if (alerts.find(patientId, alertId).isEmpty()) {
                return error(404, "not_found", "Alert not found.");
            }
            // Write-ahead: no audit event, no acknowledgement (503).
            audit.require(request, AuditEvent.builder(AuditEvent.API, ACKNOWLEDGE).actor(session)
                    .target("alert", alertId, patientId).build(200));
            return alerts.acknowledge(patientId, alertId, session.userId(), note)
                    .map(row -> json(200, alert(row, true)))
                    .orElseGet(() -> error(404, "not_found", "Alert not found."));
        });
    }

    @POST
    @Path("patients/{patientId}/simulations")
    @Audited(START_SIMULATION)
    public Response startSimulation(@Context HttpServletRequest request, @PathParam("patientId") String patientId,
                                    String body) {
        return assigned(request, patientId, session -> {
            JsonObject input = read(body);
            String deviceId = input.getString("deviceId", "");
            String scenario = input.getString("scenario", "");
            if (!SimulationService.accepts(scenario)) {
                return error(400, "invalid_scenario", "Choose normal, spike, sustained or invalid.");
            }
            boolean enabled = care.activeDevices(patientId).stream()
                    .anyMatch(device -> device.simulationEnabled() && device.id().equals(deviceId));
            if (!enabled) return error(403, "forbidden", "Simulation is unavailable for this device.");
            try {
                // Write-ahead, once the service has accepted the start: no audit event, no run (503).
                String id = simulations.start(patientId, deviceId, scenario, () ->
                        audit.require(request, AuditEvent.builder(AuditEvent.API, START_SIMULATION).actor(session)
                                .target("patient", patientId, patientId).build(202)));
                return json(202, Json.createObjectBuilder().add("id", id).build());
            } catch (SimulationService.BusyException e) {
                return error(409, "simulation_busy", "A scenario is still active. Try again shortly.");
            } catch (IOException | IllegalArgumentException e) {
                return error(503, "simulation_unavailable", "The server simulator is unavailable.");
            }
        });
    }

    @GET
    @Path("patients/{patientId}/simulations/{id}")
    @Audited(value = "simulation.read", target = "simulation", id = "id")
    public Response simulation(@Context HttpServletRequest request, @PathParam("patientId") String patientId,
                               @PathParam("id") String id) {
        return assigned(request, patientId, session -> {
            var result = simulations.read(patientId, id);
            if (result == null) return error(404, "not_found", "Simulation not found.");
            return json(200, simulationJson(result));
        });
    }

    private Response latestSimulation(String patientId, String deviceId) {
        var snapshot = simulations.latest(patientId, deviceId);
        var body = Json.createObjectBuilder();
        if (snapshot == null) body.addNull("run");
        else body.add("run", simulationJson(snapshot));
        return ok(body);
    }

    private static JsonObject simulationJson(SimulationService.Snapshot result) {
        var body = Json.createObjectBuilder().add("id", result.id()).add("deviceId", result.deviceId())
                .add("scenario", result.scenario()).add("status", result.status())
                .add("startedAt", result.startedAt().toString())
                .add("expected", result.expected()).add("measurements", readings(result.measurements()));
        if (result.error() != null) body.add("message", result.error());
        return body.build();
    }

    private JsonObject patientSummary(CareRepository.Patient patient) {
        // Both counts are the size of the status=open list (AlertRepository.openCondition).
        long open = alerts.countOpen(patient.id());
        var item = Json.createObjectBuilder().add("id", patient.id()).add("name", patient.name())
                .add("devices", devices(patient.id(), true))
                .add("openAlerts", open)
                .add("needsAcknowledgement", open);
        measurements.findLatestForPatient(patient.id())
                .ifPresentOrElse(reading -> item.add("latest", PatientMeasurementsResource.toJson(reading)),
                        () -> item.addNull("latest"));
        return item.build();
    }

    private JsonArrayBuilder devices(String patientId, boolean staff) {
        var rows = Json.createArrayBuilder();
        for (var device : care.activeDevices(patientId)) {
            var row = Json.createObjectBuilder().add("deviceId", device.id());
            if (staff) row.add("simulationEnabled", device.simulationEnabled());
            rows.add(row);
        }
        return rows;
    }

    /** {@code status=open}: every open alert, no window. Otherwise the capped list, window optional. */
    private Response alertList(String patientId, boolean staff, String status, PageQuery query) {
        boolean openOnly = switch (status == null || status.isBlank() ? "all" : status.strip()) {
            case "all" -> false;
            case "open" -> true;
            default -> throw new InvalidQueryException("invalid_status", "status must be open or all.");
        };
        if (openOnly && query.hasWindow()) {
            throw new InvalidQueryException("invalid_window", "status=open lists every open alert and takes no from or to.");
        }
        return ok(PageJson.of("alerts", alerts.page(patientId, openOnly, query), query, row -> alert(row, staff))
                .add("status", openOnly ? "open" : "all"));
    }

    private static JsonObject alert(Document alert, boolean staff) {
        var row = Json.createObjectBuilder().add("id", alert.getString("_id"))
                .add("deviceId", alert.getString("deviceId")).add("bootId", alert.getString("bootId"))
                .add("anomalyType", alert.getString("anomalyType")).add("source", alert.getString("source"))
                .add("status", alert.getDate("resolvedAt") == null ? "open" : "resolved")
                .add("confirmedAt", alert.getDate("confirmedAt").toInstant().toString());
        optionalTime(row, "startedAt", alert.getDate("startedAt"));
        optionalTime(row, "resolvedAt", alert.getDate("resolvedAt"));
        optionalTime(row, "acknowledgedAt", alert.getDate("acknowledgedAt"));
        if (staff && alert.getString("note") != null) row.add("note", alert.getString("note"));
        return row.build();
    }

    private static void optionalTime(JsonObjectBuilder row, String key, Date date) {
        if (date == null) row.addNull(key);
        else row.add(key, date.toInstant().toString());
    }

    private static JsonArrayBuilder readings(List<Measurement> measurements) {
        var rows = Json.createArrayBuilder();
        measurements.forEach(row -> rows.add(PatientMeasurementsResource.toJson(row)));
        return rows;
    }

    private Response assigned(HttpServletRequest request, String patientId, Function<AuthenticatedIdentity, Response> operation) {
        return authorized(request, Roles.PROFESSIONAL, session -> {
            if (!care.isAssigned(session.userId(), patientId) || care.findPatient(patientId).isEmpty()) {
                return error(403, "forbidden", "This patient is outside your assigned workspace.");
            }
            return operation.apply(session);
        });
    }

    private static Response authorized(HttpServletRequest request, String role, Function<AuthenticatedIdentity, Response> operation) {
        if (!(request.getAttribute(SecurityFilter.IDENTITY_ATTR) instanceof AuthenticatedIdentity session)
                || session.userId() == null || session.userId().isBlank()) {
            return error(401, "unauthorized", "Not authenticated.");
        }
        if (!session.hasRole(role)) return error(403, "forbidden", "Access denied.");
        try {
            return operation.apply(session);
        } catch (MongoException | SchemaNotReadyException e) {
            return error(503, "care_unavailable", "The care workspace is unavailable. Please try again.");
        } catch (InvalidQueryException e) {
            return error(400, e.code(), e.getMessage());
        } catch (AuditUnavailableException e) {
            return error(503, AuditUnavailableException.CODE, AuditUnavailableException.MESSAGE);
        } catch (JsonException | ClassCastException e) {
            return error(400, "invalid_request", "Invalid request.");
        }
    }

    private static JsonObject read(String body) {
        if (body == null || body.length() > 4096) throw new JsonException("Invalid request body");
        try (var reader = Json.createReader(new StringReader(body))) { return reader.readObject(); }
    }

    private static Response ok(JsonObjectBuilder body) { return json(200, body.build()); }

    private static Response error(int status, String code, String message) {
        return json(status, Json.createObjectBuilder().add("error", code).add("message", message).build());
    }

    private static Response json(int status, JsonObject body) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).entity(body.toString())
                .header("Cache-Control", "no-store").build();
    }
}
