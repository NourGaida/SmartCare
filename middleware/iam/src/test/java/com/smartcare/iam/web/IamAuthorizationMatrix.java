package com.smartcare.iam.web;

import java.util.Map;

/**
 * The IAM authorization matrix (TASK 04 Phase C): every route and the rule it must enforce.
 * IAM has no role-gated route and serves no patient data, so its cases are about whose session
 * a request can reach. {@link IamRouteGuardTest} keeps this list equal to the code;
 * {@link IamAuthorizationMatrixTest} runs at least one case per route against MongoDB.
 */
final class IamAuthorizationMatrix {

    static final Map<String, String> ROUTES = Map.of(
            "POST auth/signup", "public; always creates a PATIENT, whatever the body asks",
            "POST auth/login", "public; the email and password alone choose the account",
            "POST auth/logout", "session cookie plus its own CSRF token; deletes that session only",
            "GET session", "session cookie; returns that session's identity only",
            "GET health", "public liveness; no data",
            "GET health/ready", "public readiness; no data",
            "POST internal/v1/sessions/introspect",
            "service token (current or, during a rotation, previous) on the internal listener without forwarding"
                    + " headers, or from loopback on one JVM; not a browser route",
            "POST internal/sessions/introspect", "pre-v1 alias of the same route, same rule; kept for one release");

    private IamAuthorizationMatrix() {
    }
}
