package com.smartcare.core.audit;

/** The audit event of a state change could not be written: the change must not happen (503). */
public class AuditUnavailableException extends RuntimeException {

    public static final String CODE = "audit_unavailable";
    public static final String MESSAGE = "The audit trail is unavailable, so nothing was changed. Please try again.";

    public AuditUnavailableException(Throwable cause) {
        super("Audit write failed", cause);
    }
}
