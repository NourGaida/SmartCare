package com.smartcare.api.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a resource method whose calls are written to {@code audit_events} by {@link AuditFilter}
 * (ADR-0015). Every route that serves patient data carries it; the route guard test checks
 * that it matches the authorization matrix.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Audited {

    /** The action, for example {@code measurements.read}. */
    String value();

    /** The target type. */
    String target() default "patient";

    /** The path parameter holding the target ID; empty when the route has no single target. */
    String id() default "patientId";

    /** A /me route: the target patient is the caller, when the caller is a patient. */
    boolean self() default false;

    /**
     * {@code false} records refusals (401 and 403) only, as for a patient reading their own
     * data; {@code true} records every call.
     */
    boolean allowed() default true;
}
