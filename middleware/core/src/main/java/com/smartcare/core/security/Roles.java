package com.smartcare.core.security;

import java.util.Set;

/** Application roles shared by the IAM and API deployments. */
public final class Roles {
    public static final String PATIENT = "PATIENT";
    public static final String PROFESSIONAL = "PROFESSIONAL";
    public static final String ADMIN = "ADMIN";

    private static final Set<String> KNOWN = Set.of(PATIENT, PROFESSIONAL, ADMIN);

    private Roles() {
    }

    public static boolean isKnown(String role) {
        return role != null && KNOWN.contains(role);
    }
}
