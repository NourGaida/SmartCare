package com.smartcare.core.security;

/**
 * Names shared by the IAM and API deployments. Both WARs embed their own copy of this
 * class, so the values form the wire contract between them; no Java object crosses the
 * deployment boundary.
 *
 * <p>The contract is versioned ({@link #CONTRACT_VERSION}). Changes within a version are
 * additive only: a new optional field in a JSON document, never a renamed, removed or
 * re-typed one, because both sides read with tolerant readers ({@link IdentityJson}). A WAR
 * may be released alone only while its contract version equals the running other WAR's
 * (deploy/scripts/deploy-release.sh --only). See docs/api/contract.md and ADR-0017.
 */
public final class SecurityContract {

    /**
     * Version of the IAM-API contract: the introspection path, its request and response
     * documents, the service-token header and the session cookie. Recorded in release.json.
     */
    public static final int CONTRACT_VERSION = 1;

    /** Host-only, HttpOnly session cookie issued by IAM and read by API. */
    public static final String SESSION_COOKIE = "SMARTCARE_SESSION";

    /** Header carrying the per-session CSRF token on state-changing requests. */
    public static final String CSRF_HEADER = "X-CSRF-Token";

    /** Header authenticating API to the private IAM introspection endpoint. */
    public static final String SERVICE_TOKEN_HEADER = "X-SmartCare-Service-Token";

    /** Path of the private introspection endpoint, relative to the IAM REST base (contract v1). */
    public static final String INTROSPECTION_PATH = "internal/v1/sessions/introspect";

    /**
     * Unversioned path used before contract v1. IAM still answers it for one release, so an
     * API WAR from before TASK 03 keeps working during a paired upgrade; remove it in the next
     * contract change.
     */
    public static final String LEGACY_INTROSPECTION_PATH = "internal/sessions/introspect";

    /** Environment variable holding the current API-to-IAM service secret (fallback form). */
    public static final String SERVICE_TOKEN_ENV = "SMARTCARE_SERVICE_TOKEN";

    /** Environment variable naming a file that holds the current service secret (preferred). */
    public static final String SERVICE_TOKEN_FILE_ENV = "SMARTCARE_SERVICE_TOKEN_FILE";

    /** IAM only: the previous service secret, accepted during a rotation (fallback form). */
    public static final String SERVICE_TOKEN_PREVIOUS_ENV = "SMARTCARE_SERVICE_TOKEN_PREVIOUS";

    /** IAM only: file holding the previous service secret; empty or absent means none. */
    public static final String SERVICE_TOKEN_PREVIOUS_FILE_ENV = "SMARTCARE_SERVICE_TOKEN_PREVIOUS_FILE";

    /** Environment variable overriding the IAM REST base used by API. */
    public static final String IAM_URL_ENV = "SMARTCARE_IAM_URL";

    /**
     * IAM only: the local port of the internal listener (8081 in the two-JVM stack). When set,
     * introspection answers only on that port and only to callers that send no forwarding
     * headers. When absent (one JVM), it answers only to loopback callers.
     */
    public static final String INTERNAL_PORT_ENV = "SMARTCARE_IAM_INTERNAL_PORT";

    /**
     * API only: seconds an active introspection result may be reused. Default 0 (off): every
     * request is introspected, so logout and account changes take effect at once. Enabling it
     * is a documented deviation from the scope (ADR-0017) and needs approval.
     */
    public static final String INTROSPECTION_CACHE_TTL_ENV = "SMARTCARE_INTROSPECTION_CACHE_TTL_SECONDS";

    private SecurityContract() {
    }
}
