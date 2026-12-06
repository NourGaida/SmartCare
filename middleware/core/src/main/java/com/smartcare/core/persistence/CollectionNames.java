package com.smartcare.core.persistence;

/**
 * MongoDB collection names. IAM owns users, sessions and login attempts; API owns the
 * care, device and measurement collections and reads patient names and roles from the
 * user_directory view only. Both insert into audit_events and can do nothing else with it
 * (ADR-0015, ADR-0017). Each JVM's MongoDB role is in deploy/mongo/smartcare-roles.json.
 */
public final class CollectionNames {
    public static final String AUDIT_EVENTS = "audit_events";
    public static final String USERS = "users";
    /** Read-only view over users: userId, displayName, role, active (UserDirectory). */
    public static final String USER_DIRECTORY = "user_directory";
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
