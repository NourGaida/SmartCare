package com.smartcare.core.security;

import java.util.Optional;

/**
 * Shared secret that authenticates API to IAM's private introspection endpoint.
 * The value comes from {@code SMARTCARE_SERVICE_TOKEN} (or the system property
 * {@code smartcare.service.token}) and must be at least {@value #MIN_LENGTH} characters.
 * When it is missing or too short the endpoint stays closed.
 */
public final class ServiceToken {

    public static final int MIN_LENGTH = 32;
    static final String PROPERTY = "smartcare.service.token";

    private final String value;

    private ServiceToken(String value) {
        this.value = value;
    }

    public static ServiceToken fromEnvironment() {
        return of(System.getProperty(PROPERTY, System.getenv(SecurityContract.SERVICE_TOKEN_ENV)));
    }

    public static ServiceToken of(String raw) {
        String trimmed = raw == null ? null : raw.trim();
        return new ServiceToken(trimmed != null && trimmed.length() >= MIN_LENGTH ? trimmed : null);
    }

    public boolean isConfigured() {
        return value != null;
    }

    public Optional<String> value() {
        return Optional.ofNullable(value);
    }

    /** Constant-time comparison; always false when no valid token is configured. */
    public boolean matches(String provided) {
        return value != null && Csrf.matches(value, provided);
    }
}
