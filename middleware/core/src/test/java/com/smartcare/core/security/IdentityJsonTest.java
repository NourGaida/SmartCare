package com.smartcare.core.security;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class IdentityJsonTest {

    private static final Instant EXPIRES = Instant.parse("2026-11-30T18:00:00Z");

    @Test
    void activeIdentityRoundTrips() {
        var identity = new AuthenticatedIdentity("u-1", Roles.PROFESSIONAL, "csrf-1", EXPIRES);
        assertEquals(identity, IdentityJson.parse(IdentityJson.active(identity)).orElseThrow());
    }

    @Test
    void inactiveOrMalformedDocumentsYieldNoIdentity() {
        assertTrue(IdentityJson.parse(IdentityJson.inactive()).isEmpty());
        assertTrue(IdentityJson.parse(null).isEmpty());
        assertTrue(IdentityJson.parse("").isEmpty());
        assertTrue(IdentityJson.parse("[]").isEmpty());
        assertTrue(IdentityJson.parse("{not json").isEmpty());
        assertTrue(IdentityJson.parse("{\"active\":\"true\",\"userId\":\"u\"}").isEmpty());
        assertTrue(IdentityJson.parse("{\"active\":true,\"userId\":\"u\",\"role\":\"ROOT\","
                + "\"csrfToken\":\"c\",\"expiresAt\":\"2026-11-30T18:00:00Z\"}").isEmpty());
        assertTrue(IdentityJson.parse("{\"active\":true,\"userId\":\"\",\"role\":\"PATIENT\","
                + "\"csrfToken\":\"c\",\"expiresAt\":\"2026-11-30T18:00:00Z\"}").isEmpty());
        assertTrue(IdentityJson.parse("{\"active\":true,\"userId\":\"u\",\"role\":\"PATIENT\","
                + "\"csrfToken\":\"c\",\"expiresAt\":\"tomorrow\"}").isEmpty());
        assertTrue(IdentityJson.parse("{\"active\":true,\"userId\":\"u\",\"role\":\"PATIENT\","
                + "\"expiresAt\":\"2026-11-30T18:00:00Z\"}").isEmpty());
        assertTrue(IdentityJson.parse("x".repeat(5000)).isEmpty());
    }
}
