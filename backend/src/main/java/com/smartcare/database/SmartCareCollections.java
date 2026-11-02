package com.smartcare.database;

import java.util.List;

public final class SmartCareCollections {

    public static final String USERS = "users";
    public static final String DEVICES = "devices";
    public static final String MEASUREMENTS = "measurements";
    public static final String SCORES = "scores";
    public static final String ALERTS = "alerts";
    public static final String AUDIT = "audit";
    public static final String CONFIGURATION = "configuration";

    public static final List<String> INITIAL_COLLECTIONS = List.of(
        USERS,
        DEVICES,
        MEASUREMENTS,
        SCORES,
        ALERTS,
        AUDIT,
        CONFIGURATION
    );

    private SmartCareCollections() {
    }
}
