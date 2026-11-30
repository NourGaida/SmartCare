package com.smartcare.api.security;

import com.smartcare.core.security.AuthenticatedIdentity;

/** Verifies a browser session with the IAM authority. */
public interface IdentityVerifier {

    Verification verify(String sessionId);

    enum Status { AUTHENTICATED, UNAUTHENTICATED, UNAVAILABLE }

    record Verification(Status status, AuthenticatedIdentity identity) {
        public static Verification authenticated(AuthenticatedIdentity identity) {
            return new Verification(Status.AUTHENTICATED, identity);
        }

        public static Verification unauthenticated() {
            return new Verification(Status.UNAUTHENTICATED, null);
        }

        public static Verification unavailable() {
            return new Verification(Status.UNAVAILABLE, null);
        }
    }
}
