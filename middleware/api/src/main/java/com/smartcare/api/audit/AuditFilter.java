package com.smartcare.api.audit;

import com.smartcare.api.security.SecurityFilter;
import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.ext.Provider;

import java.lang.reflect.Method;

/**
 * Writes the audit event of every call to an {@link Audited} resource method, once the status
 * is known (ADR-0015). It also sees the 401 and 403 answers of {@link SecurityFilter}: JAX-RS
 * passes an aborted request through the response filters, and the method is already matched.
 * Exactly one event per request: when the resource wrote a write-ahead event, nothing is added
 * unless the request ends with another status, which then gets its own event.
 */
@Provider
public class AuditFilter implements ContainerResponseFilter {

    // Package-private, not public: WELD-000075.
    @Inject AuditTrail audit;
    @Context ResourceInfo resourceInfo;

    public AuditFilter() {
    }

    /** For tests that run the filter without RESTEasy. */
    public AuditFilter(AuditTrail audit, ResourceInfo resourceInfo) {
        this.audit = audit;
        this.resourceInfo = resourceInfo;
    }

    @Override
    public void filter(ContainerRequestContext request, ContainerResponseContext response) {
        Method method = resourceInfo == null ? null : resourceInfo.getResourceMethod();
        Audited audited = method == null ? null : method.getAnnotation(Audited.class);
        if (audited == null) {
            return;
        }
        int status = response.getStatus();
        Object recorded = request.getProperty(AuditTrail.RECORDED);
        boolean skip = recorded != null
                ? recorded.equals(status)
                : !audited.allowed() && status != 401 && status != 403;
        if (skip) {
            return;
        }
        audit.record(AuditTrail.event(audited, request.getProperty(SecurityFilter.IDENTITY_ATTR),
                name -> request.getUriInfo().getPathParameters().getFirst(name), status));
    }
}
