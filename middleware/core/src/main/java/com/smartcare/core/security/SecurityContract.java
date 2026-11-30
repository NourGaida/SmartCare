package com.smartcare.core.security;

/**
 * Names shared by the IAM and API deployments. Both WARs embed their own copy of this
 * class, so the values form the wire contract between them; no Java object crosses the
 * deployment boundary.
 */
public final class SecurityContract {

    /** Host-only, HttpOnly session cookie issued by IAM and read by API. */
    public static final String SESSION_COOKIE = "SMARTCARE_SESSION";

    /** Header carrying the per-session CSRF token on state-changing requests. */
    public static final String CSRF_HEADER = "X-CSRF-Token";

    /** Header authenticating API to the private IAM introspection endpoint. */
    public static final String SERVICE_TOKEN_HEADER = "X-SmartCare-Service-Token";

    /** Path of the private introspection endpoint, relative to the IAM REST base. */
    public static final String INTROSPECTION_PATH = "internal/sessions/introspect";

    /** Environment variable holding the shared API-to-IAM service secret. */
    public static final String SERVICE_TOKEN_ENV = "SMARTCARE_SERVICE_TOKEN";

    /** Environment variable overriding the IAM REST base used by API. */
    public static final String IAM_URL_ENV = "SMARTCARE_IAM_URL";

    private SecurityContract() {
    }
}
