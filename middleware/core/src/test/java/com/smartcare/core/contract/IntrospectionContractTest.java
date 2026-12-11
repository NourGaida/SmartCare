package com.smartcare.core.contract;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.Roles;
import com.smartcare.core.security.SecurityContract;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The IAM-API wire contract, version 1 (ADR-0016, docs/api/contract.md). This class is packaged
 * in core's test JAR and runs in the core, iam and api builds, each against the core classes that
 * WAR embeds. A failure here means a WAR would no longer understand the other one: bump
 * {@link SecurityContract#CONTRACT_VERSION} and release both WARs together.
 */
class IntrospectionContractTest {

    private static final AuthenticatedIdentity IDENTITY = new AuthenticatedIdentity(
            "u-contract", Roles.PROFESSIONAL, "csrf-contract", Instant.parse("2026-12-06T18:00:00Z"));

    /** A v1 response exactly as IAM 1.0 (contract v1) writes it. */
    private static final String V1_ACTIVE = "{\"active\":true,\"userId\":\"u-contract\",\"role\":\"PROFESSIONAL\","
            + "\"csrfToken\":\"csrf-contract\",\"expiresAt\":\"2026-12-06T18:00:00Z\"}";

    @Test
    void versionAndNamesAreFixedForContractV1() {
        assertEquals(1, SecurityContract.CONTRACT_VERSION, "changing the contract needs a new version and a paired release");
        assertEquals("internal/v1/sessions/introspect", SecurityContract.INTROSPECTION_PATH);
        assertEquals("internal/sessions/introspect", SecurityContract.LEGACY_INTROSPECTION_PATH);
        assertEquals("X-SmartCare-Service-Token", SecurityContract.SERVICE_TOKEN_HEADER);
        assertEquals("SMARTCARE_SESSION", SecurityContract.SESSION_COOKIE);
        assertEquals("X-CSRF-Token", SecurityContract.CSRF_HEADER);
    }

    @Test
    void requestCarriesOnlyTheSessionId() {
        JsonObject request = Json.createReader(new StringReader(IdentityJson.request("cookie-value"))).readObject();
        assertEquals(Set.of("sessionId"), request.keySet());
        assertEquals("cookie-value", request.getString("sessionId"));
    }

    @Test
    void activeResponseKeepsEveryV1Field() {
        JsonObject response = Json.createReader(new StringReader(IdentityJson.active(IDENTITY))).readObject();
        assertTrue(response.keySet().containsAll(Set.of("active", "userId", "role", "csrfToken", "expiresAt")),
                "v1 fields may only be added to, never removed: " + response.keySet());
        assertEquals(IDENTITY, IdentityJson.parse(IdentityJson.active(IDENTITY)).orElseThrow());
    }

    @Test
    void aStoredV1ResponseIsStillUnderstood() {
        assertEquals(IDENTITY, IdentityJson.parse(V1_ACTIVE).orElseThrow());
        assertTrue(IdentityJson.parse("{\"active\":false}").isEmpty());
    }

    @Test
    void unknownFieldsAreIgnoredSoAdditiveChangesAreSafe() {
        String withExtras = V1_ACTIVE.substring(0, V1_ACTIVE.length() - 1)
                + ",\"displayName\":\"Dr X\",\"scopes\":[\"a\",\"b\"],\"meta\":{\"v\":2}}";
        assertEquals(IDENTITY, IdentityJson.parse(withExtras).orElseThrow());
        assertTrue(IdentityJson.parse("{\"active\":false,\"reason\":\"expired\"}").isEmpty());
    }

    @Test
    void anythingButAWellFormedActiveDocumentMeansNotAuthenticated() {
        for (String body : new String[] {null, "", "{}", "[]", "{\"active\":\"true\"}",
                V1_ACTIVE.replace("\"PROFESSIONAL\"", "\"ROOT\""),
                V1_ACTIVE.replace(",\"csrfToken\":\"csrf-contract\"", "")}) {
            assertTrue(IdentityJson.parse(body).isEmpty(), String.valueOf(body));
        }
    }
}
