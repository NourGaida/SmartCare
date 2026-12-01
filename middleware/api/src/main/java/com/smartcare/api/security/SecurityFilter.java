package com.smartcare.api.security;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Csrf;
import com.smartcare.core.security.SecurityContract;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

import java.util.Set;

/**
 * Authenticates every non-public API request by asking IAM about the session cookie, then
 * enforces the CSRF token on state-changing methods. Resources read the verified identity
 * from {@link #IDENTITY_ATTR}; role, ownership and assignment checks stay in the resources.
 */
@Provider
@Priority(Priorities.AUTHENTICATION)
public class SecurityFilter implements ContainerRequestFilter {

    public static final String IDENTITY_ATTR = "smartcare.identity";
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");
    private static final Set<String> PUBLIC_GET_PATHS = Set.of(
            "health", "health/database", "health/ingestion");

    // Package-private, not public: CDI (Weld) rejects a public field on a normal-scoped
    // bean (WELD-000075). Tests inject a double through setVerifier(...).
    @Inject IdentityVerifier verifier;

    /** Test seam for injecting an in-memory verifier; production uses CDI field injection. */
    public void setVerifier(IdentityVerifier verifier) {
        this.verifier = verifier;
    }

    @Override
    public void filter(ContainerRequestContext ctx) {
        String path = ctx.getUriInfo().getPath();
        String method = ctx.getMethod();
        if (isPublicRoute(path, method)) {
            return;
        }
        Cookie cookie = ctx.getCookies().get(SecurityContract.SESSION_COOKIE);
        String sessionId = cookie == null ? null : cookie.getValue();
        if (sessionId == null || sessionId.isBlank()) {
            abort(ctx, 401, "unauthorized", "Not authenticated");
            return;
        }
        IdentityVerifier.Verification verification = verifier.verify(sessionId);
        switch (verification.status()) {
            case UNAVAILABLE -> {
                abort(ctx, 503, "identity_unavailable", "Sign-in service is unavailable. Please try again.");
                return;
            }
            case UNAUTHENTICATED -> {
                abort(ctx, 401, "unauthorized", "Not authenticated");
                return;
            }
            case AUTHENTICATED -> { }
        }
        AuthenticatedIdentity identity = verification.identity();
        ctx.setProperty(IDENTITY_ATTR, identity);
        if (!SAFE.contains(method) && !Csrf.matches(identity.csrfToken(), ctx.getHeaderString(SecurityContract.CSRF_HEADER))) {
            abort(ctx, 403, "csrf_invalid", "Invalid or missing CSRF token");
        }
    }

    static boolean isPublicRoute(String rawPath, String method) {
        return "GET".equalsIgnoreCase(method) && PUBLIC_GET_PATHS.contains(normalizePath(rawPath));
    }

    static String normalizePath(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        String p = rawPath;
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private static void abort(ContainerRequestContext ctx, int status, String code, String message) {
        String json = Json.createObjectBuilder().add("error", code).add("message", message).build().toString();
        try {
            ctx.abortWith(Response.status(status).type(MediaType.APPLICATION_JSON)
                    .header("Cache-Control", "no-store").entity(json).build());
        } catch (RuntimeException e) {
            ctx.abortWith(new SimpleJsonResponse(status, json));
        }
    }

    static final class SimpleJsonResponse extends Response {
        private final int status;
        private final Object entity;

        SimpleJsonResponse(int status, Object entity) {
            this.status = status;
            this.entity = entity;
        }

        @Override public int getStatus() { return status; }
        @Override public StatusType getStatusInfo() { return Status.fromStatusCode(status); }
        @Override public Object getEntity() { return entity; }
        @Override public <T> T readEntity(Class<T> entityType) { throw new UnsupportedOperationException(); }
        @Override public <T> T readEntity(jakarta.ws.rs.core.GenericType<T> entityType) { throw new UnsupportedOperationException(); }
        @Override public <T> T readEntity(Class<T> entityType, java.lang.annotation.Annotation[] annotations) { throw new UnsupportedOperationException(); }
        @Override public <T> T readEntity(jakarta.ws.rs.core.GenericType<T> entityType, java.lang.annotation.Annotation[] annotations) { throw new UnsupportedOperationException(); }
        @Override public boolean hasEntity() { return entity != null; }
        @Override public boolean bufferEntity() { return false; }
        @Override public void close() { }
        @Override public MediaType getMediaType() { return MediaType.APPLICATION_JSON_TYPE; }
        @Override public java.util.Locale getLanguage() { return null; }
        @Override public int getLength() { return -1; }
        @Override public java.util.Set<String> getAllowedMethods() { return Set.of(); }
        @Override public java.util.Map<String, jakarta.ws.rs.core.NewCookie> getCookies() { return java.util.Map.of(); }
        @Override public jakarta.ws.rs.core.EntityTag getEntityTag() { return null; }
        @Override public java.util.Date getDate() { return null; }
        @Override public java.util.Date getLastModified() { return null; }
        @Override public java.net.URI getLocation() { return null; }
        @Override public java.util.Set<jakarta.ws.rs.core.Link> getLinks() { return Set.of(); }
        @Override public boolean hasLink(String relation) { return false; }
        @Override public jakarta.ws.rs.core.Link getLink(String relation) { return null; }
        @Override public jakarta.ws.rs.core.Link.Builder getLinkBuilder(String relation) { return null; }
        @Override public MultivaluedMap<String, Object> getMetadata() { return new MultivaluedHashMap<>(); }
        @Override public MultivaluedMap<String, String> getStringHeaders() { return new MultivaluedHashMap<>(); }
        @Override public String getHeaderString(String name) { return null; }
    }
}
