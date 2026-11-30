package com.smartcare.core.security;

import java.time.Instant;
import java.util.Objects;

/**
 * Identity verified by IAM for one request. API receives it as JSON from the private
 * introspection endpoint and never sees passwords, password hashes or raw session storage.
 */
public record AuthenticatedIdentity(String userId, String role, String csrfToken, Instant expiresAt) {

    public AuthenticatedIdentity {
        if (userId == null || userId.isBlank()) throw new IllegalArgumentException("userId");
        if (!Roles.isKnown(role)) throw new IllegalArgumentException("role");
        if (csrfToken == null || csrfToken.isBlank()) throw new IllegalArgumentException("csrfToken");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public boolean hasRole(String expected) {
        return role.equals(expected);
    }
}
