package com.smartcare.core.persistence;

/**
 * MongoDB collection names. IAM owns users, sessions and login attempts; API owns the
 * care, device and measurement collections and reads users only to display patient names.
 * Both write audit_events, insert only (ADR-0015).
 */
public final class CollectionNames {
    public static final String AUDIT_EVENTS = "audit_events";
    public static final String USERS = "users";
    public static final String SESSIONS = "sessions";
    public static final String LOGIN_ATTEMPTS = "login_attempts";
    public static final String MEASUREMENTS = "measurements";
    public static final String DEVICES = "devices";
    public static final String DEVICE_OWNERSHIP = "device_ownership";
    public static final String ASSIGNMENTS = "assignments";
    public static final String ML_PREDICTIONS = "ml_predictions";

    private CollectionNames() {
    }
}
