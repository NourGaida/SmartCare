package com.smartcare.api.security;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The API authorization matrix (TASK 04 Phases C and D): one row per route, the access rule it
 * must enforce and what it writes to the audit trail. {@link ApiRouteGuardTest} fails the build
 * when a route exists in the code but not here (or here but not in the code), or when its
 * {@code @Audited} annotation disagrees with its row; {@link ApiAuthorizationMatrixTest} runs
 * every row against MongoDB with two patients, two professionals, an admin and an anonymous
 * caller, and counts the audit events of every request.
 */
final class ApiAuthorizationMatrix {

    enum Access {
        /** Served to anonymous callers; the body never carries patient data; not audited. */
        PUBLIC,
        /** Shared operational status for authenticated portal sessions. */
        AUTHENTICATED,
        /** Any authenticated account; ownership is always the caller's userId. */
        SESSION,
        /** The patient's own data (/me): the session alone chooses the patient. */
        PATIENT_SELF,
        /** The professional's list of assigned patients. */
        PROFESSIONAL_LIST,
        /** One patient's data, only for a professional assigned to that patient. */
        ASSIGNED,
        /** Operational data with no patient in it, for the ADMIN role only; not audited. */
        ADMIN
    }

    /** What a route writes to {@code audit_events}. */
    enum Audit {
        /** Nothing (public routes). */
        NONE,
        /** One event for each 401 or 403 only: a patient reading their own data. */
        REFUSALS,
        /** One event for every call: professional reads, exports and every state change. */
        EVERY_CALL
    }

    /** The seeded identifiers of one patient. None may appear in a response to another caller. */
    record Owner(String patientId, String name, String deviceId, String alertId, String runId, String predictionId) {
        List<String> markers() {
            return List.of(patientId, name, deviceId, alertId, runId, predictionId);
        }
    }

    /** Path parameters, query parameters and body of one request. */
    record Call(Map<String, String> path, Map<String, String> query, String body) {
    }

    /** A route-specific case, run as professional P: A's path carrying one of B's identifiers. */
    record Probe(String name, BiFunction<Owner, Owner, Call> call, int expected) {
    }

    /**
     * @param ok     the status of an allowed call
     * @param target the call aimed at one patient's data; for /me routes, that patient's
     *               identifiers forged into the query (they must change nothing)
     * @param marker the identifier an allowed body must contain, or null when it returns none
     * @param action the audit action, or null for a public route
     */
    record Route(String key, Access access, int ok, Function<Owner, Call> target,
                 Function<Owner, String> marker, List<Probe> probes, String action, Audit audit) {
        boolean writes() {
            return !"GET".equals(RouteCatalog.verb(key));
        }

        /** Audit events expected for a call that ended with {@code status}. */
        int events(int status) {
            return switch (audit) {
                case NONE -> 0;
                case REFUSALS -> status == 401 || status == 403 ? 1 : 0;
                case EVERY_CALL -> 1;
            };
        }
    }

    static final String NOTE = "{\"note\":\"Reviewed in the authorization matrix\"}";

    static final List<Route> ROUTES = List.of(
            open("GET health"),
            open("GET health/database"),
            open("GET health/ingestion"),
            new Route("GET admin/ingestion", Access.ADMIN, 200, owner -> none(), owner -> "auditWriteFailures", List.of(),
                    null, Audit.NONE),
            session("GET push/public-key", 200, null, Audit.NONE),
            session("GET me/push-subscriptions", 200, null, Audit.NONE),
            session("POST me/push-subscriptions", 200, "push.subscribe", Audit.EVERY_CALL),
            session("DELETE me/push-subscriptions/{id}", 404, "push.unsubscribe", Audit.EVERY_CALL),
            new Route("GET patients", Access.PROFESSIONAL_LIST, 200, owner -> none(), Owner::name, List.of(),
                    "patients.list", Audit.EVERY_CALL),
            assigned("GET patients/{patientId}/measurements", "measurements.read", Owner::deviceId),
            assigned("GET patients/{patientId}/measurements/export", "measurements.export", Owner::deviceId),
            assigned("GET patients/{patientId}/alerts", "alerts.read", Owner::alertId),
            assigned("GET patients/{patientId}/latest-simulation", "simulation.read", Owner::runId,
                    new Probe("P, B's device in the query under A's path", (a, b) ->
                            new Call(Map.of("patientId", a.patientId()), Map.of("deviceId", b.deviceId()), null), 200)),
            new Route("GET patients/{patientId}/simulations/{id}", Access.ASSIGNED, 200,
                    owner -> new Call(Map.of("patientId", owner.patientId(), "id", owner.runId()), Map.of(), null),
                    Owner::runId,
                    List.of(new Probe("P, B's run under A's path", (a, b) ->
                            new Call(Map.of("patientId", a.patientId(), "id", b.runId()), Map.of(), null), 404)),
                    "simulation.read", Audit.EVERY_CALL),
            new Route("POST patients/{patientId}/alerts/{alertId}/acknowledgements", Access.ASSIGNED, 200,
                    owner -> new Call(Map.of("patientId", owner.patientId(), "alertId", owner.alertId()), Map.of(), NOTE),
                    Owner::alertId,
                    List.of(new Probe("P, B's alert under A's path", (a, b) ->
                            new Call(Map.of("patientId", a.patientId(), "alertId", b.alertId()), Map.of(), NOTE), 404)),
                    "alert.acknowledge", Audit.EVERY_CALL),
            new Route("POST patients/{patientId}/simulations", Access.ASSIGNED, 202,
                    owner -> new Call(Map.of("patientId", owner.patientId()), Map.of(), scenario(owner.deviceId())),
                    null,
                    List.of(new Probe("P, B's device in the body under A's path", (a, b) ->
                            new Call(Map.of("patientId", a.patientId()), Map.of(), scenario(b.deviceId())), 403)),
                    "simulation.start", Audit.EVERY_CALL),
            self("GET me/alerts", "alerts.read", Owner::alertId, Audit.REFUSALS),
            self("GET me/devices", "devices.read", Owner::deviceId, Audit.REFUSALS),
            self("GET me/latest-simulation", "simulation.read", Owner::runId, Audit.REFUSALS),
            self("GET me/measurements", "measurements.read", Owner::deviceId, Audit.REFUSALS),
            self("GET me/measurements/export", "measurements.export", Owner::deviceId, Audit.EVERY_CALL),
            assigned("GET patients/{patientId}/predictions", "predictions.read", Owner::predictionId),
            new Route("GET ml/model-status", Access.AUTHENTICATED, 200, owner -> none(), null,
                    List.of(), null, Audit.NONE),
            self("GET me/predictions", "predictions.read", Owner::predictionId, Audit.REFUSALS));

    private ApiAuthorizationMatrix() {
    }

    private static Route open(String key) {
        return new Route(key, Access.PUBLIC, 200, owner -> none(), null, List.of(), null, Audit.NONE);
    }

    private static Route session(String key, int status, String action, Audit audit) {
        return new Route(key, Access.SESSION, status, owner -> new Call(
                key.startsWith("DELETE") ? Map.of("id", "00000000-0000-4000-8000-000000000001") : Map.of(),
                Map.of("userId", owner.patientId()), key.startsWith("POST")
                ? com.smartcare.api.push.PushFixtures.body("https://fcm.googleapis.com/" + owner.patientId()) : null),
                null, List.of(), action, audit);
    }

    private static Route assigned(String key, String action, Function<Owner, String> marker, Probe... probes) {
        return new Route(key, Access.ASSIGNED, 200,
                owner -> new Call(Map.of("patientId", owner.patientId()), Map.of(), null), marker, List.of(probes),
                action, Audit.EVERY_CALL);
    }

    // A /me route has no patient parameter: these forged ones are not bound by JAX-RS, and the
    // matrix checks that they change nothing.
    private static Route self(String key, String action, Function<Owner, String> marker, Audit audit) {
        return new Route(key, Access.PATIENT_SELF, 200,
                owner -> new Call(Map.of(), Map.of("patientId", owner.patientId(), "userId", owner.patientId(),
                        "deviceId", owner.deviceId()), null),
                marker, List.of(), action, audit);
    }

    private static Call none() {
        return new Call(Map.of(), Map.of(), null);
    }

    private static String scenario(String deviceId) {
        return "{\"deviceId\":\"" + deviceId + "\",\"scenario\":\"normal\"}";
    }
}
