package com.smartcare.api.security;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The API authorization matrix (TASK 04 Phase C): one row per route and the access rule it must
 * enforce. {@link ApiRouteGuardTest} fails the build when a route exists in the code but not
 * here (or here but not in the code); {@link ApiAuthorizationMatrixTest} runs every row
 * against MongoDB with two patients, two professionals, an admin and an anonymous caller.
 */
final class ApiAuthorizationMatrix {

    enum Access {
        /** Served to anonymous callers; the body never carries patient data. */
        PUBLIC,
        /** The patient's own data (/me): the session alone chooses the patient. */
        PATIENT_SELF,
        /** The professional's list of assigned patients. */
        PROFESSIONAL_LIST,
        /** One patient's data, only for a professional assigned to that patient. */
        ASSIGNED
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
     */
    record Route(String key, Access access, int ok, Function<Owner, Call> target,
                 Function<Owner, String> marker, List<Probe> probes) {
        boolean writes() {
            return !"GET".equals(RouteCatalog.verb(key));
        }
    }

    static final String NOTE = "{\"note\":\"Reviewed in the authorization matrix\"}";

    static final List<Route> ROUTES = List.of(
            new Route("GET health", Access.PUBLIC, 200, owner -> none(), null, List.of()),
            new Route("GET health/database", Access.PUBLIC, 200, owner -> none(), null, List.of()),
            new Route("GET health/ingestion", Access.PUBLIC, 200, owner -> none(), null, List.of()),
            new Route("GET patients", Access.PROFESSIONAL_LIST, 200, owner -> none(), Owner::name, List.of()),
            assigned("GET patients/{patientId}/measurements", Owner::deviceId),
            assigned("GET patients/{patientId}/measurements/export", Owner::deviceId),
            assigned("GET patients/{patientId}/alerts", Owner::alertId),
            assigned("GET patients/{patientId}/latest-simulation", Owner::runId,
                    new Probe("P, B's device in the query under A's path", (a, b) ->
                            new Call(Map.of("patientId", a.patientId()), Map.of("deviceId", b.deviceId()), null), 200)),
            new Route("GET patients/{patientId}/simulations/{id}", Access.ASSIGNED, 200,
                    owner -> new Call(Map.of("patientId", owner.patientId(), "id", owner.runId()), Map.of(), null),
                    Owner::runId,
                    List.of(new Probe("P, B's run under A's path", (a, b) ->
                            new Call(Map.of("patientId", a.patientId(), "id", b.runId()), Map.of(), null), 404))),
            new Route("POST patients/{patientId}/alerts/{alertId}/acknowledgements", Access.ASSIGNED, 200,
                    owner -> new Call(Map.of("patientId", owner.patientId(), "alertId", owner.alertId()), Map.of(), NOTE),
                    Owner::alertId,
                    List.of(new Probe("P, B's alert under A's path", (a, b) ->
                            new Call(Map.of("patientId", a.patientId(), "alertId", b.alertId()), Map.of(), NOTE), 404))),
            new Route("POST patients/{patientId}/simulations", Access.ASSIGNED, 202,
                    owner -> new Call(Map.of("patientId", owner.patientId()), Map.of(), scenario(owner.deviceId())),
                    null,
                    List.of(new Probe("P, B's device in the body under A's path", (a, b) ->
                            new Call(Map.of("patientId", a.patientId()), Map.of(), scenario(b.deviceId())), 403))),
            self("GET me/alerts", Owner::alertId),
            self("GET me/devices", Owner::deviceId),
            self("GET me/latest-simulation", Owner::runId),
            self("GET me/measurements", Owner::deviceId),
            self("GET me/measurements/export", Owner::deviceId),
            self("GET me/predictions", Owner::predictionId));

    private ApiAuthorizationMatrix() {
    }

    private static Route assigned(String key, Function<Owner, String> marker, Probe... probes) {
        return new Route(key, Access.ASSIGNED, 200,
                owner -> new Call(Map.of("patientId", owner.patientId()), Map.of(), null), marker, List.of(probes));
    }

    // A /me route has no patient parameter: these forged ones are not bound by JAX-RS, and the
    // matrix checks that they change nothing.
    private static Route self(String key, Function<Owner, String> marker) {
        return new Route(key, Access.PATIENT_SELF, 200,
                owner -> new Call(Map.of(), Map.of("patientId", owner.patientId(), "userId", owner.patientId(),
                        "deviceId", owner.deviceId()), null),
                marker, List.of());
    }

    private static Call none() {
        return new Call(Map.of(), Map.of(), null);
    }

    private static String scenario(String deviceId) {
        return "{\"deviceId\":\"" + deviceId + "\",\"scenario\":\"normal\"}";
    }
}
