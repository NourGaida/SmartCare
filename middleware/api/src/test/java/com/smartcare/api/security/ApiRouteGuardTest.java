package com.smartcare.api.security;

import com.smartcare.api.CareResource;
import com.smartcare.api.audit.Audited;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// No MongoDB: this guard runs on every build, locally too.
class ApiRouteGuardTest {

    @Test
    void everyRouteInTheCodeIsInTheMatrixAndNothingElse() {
        Set<String> code = RouteCatalog.discover(CareResource.class).keySet();
        Set<String> matrix = ApiAuthorizationMatrix.ROUTES.stream().map(ApiAuthorizationMatrix.Route::key)
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(List.of(), unlisted(code, matrix),
                "Routes in the code but not in ApiAuthorizationMatrix: add a row with their access rule.");
        assertEquals(List.of(), unlisted(matrix, code),
                "Rows in ApiAuthorizationMatrix with no route in the code: remove or rename them.");
        assertEquals(matrix.size(), ApiAuthorizationMatrix.ROUTES.size(), "A route is listed twice in the matrix.");
        assertTrue(code.size() >= 17, "Route discovery found too few routes: " + code);
    }

    @Test
    void everyRouteDeclaresTheAuditOfItsMatrixRow() {
        Map<String, Method> code = RouteCatalog.discover(CareResource.class);
        List<String> problems = new ArrayList<>();
        for (ApiAuthorizationMatrix.Route row : ApiAuthorizationMatrix.ROUTES) {
            Method method = code.get(row.key());
            if (method == null) {
                continue; // reported by the test above
            }
            Audited audited = method.getAnnotation(Audited.class);
            String found = audited == null ? "not audited"
                    : audited.value() + (audited.allowed() ? ", every call" : ", refusals only")
                    + (audited.self() ? ", caller is the target" : "");
            String expected = row.action() == null ? "not audited"
                    : row.action() + (row.audit() == ApiAuthorizationMatrix.Audit.EVERY_CALL ? ", every call" : ", refusals only")
                    + (row.access() == ApiAuthorizationMatrix.Access.PATIENT_SELF ? ", caller is the target" : "");
            if (!found.equals(expected)) {
                problems.add(row.key() + ": the matrix expects " + expected + ", @Audited says " + found);
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void anUnlistedRouteIsReported() {
        Set<String> code = RouteCatalog.routesOf(List.of(ExtraResource.class)).keySet();
        assertEquals(Set.of("GET extra/{id}", "LOCATOR extra/{id}/child"), code);
        assertEquals(List.of("GET extra/{id}", "LOCATOR extra/{id}/child"), unlisted(code, Set.of()));
    }

    static List<String> unlisted(Set<String> found, Set<String> listed) {
        return found.stream().filter(route -> !listed.contains(route)).sorted().toList();
    }

    @Path("/extra/")
    public static class ExtraResource {
        @GET
        @Path("{id}")
        public Response get() {
            return null;
        }

        @Path("/{id}/child")
        public Object child() {
            return null;
        }
    }
}
