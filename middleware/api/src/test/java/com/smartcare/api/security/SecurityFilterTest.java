package com.smartcare.api.security;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.*;
import org.junit.jupiter.api.*;

import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

// The filter only talks to IAM through IdentityVerifier, so these tests need neither
// MongoDB nor a running IAM deployment.
class SecurityFilterTest {

    private static final AuthenticatedIdentity PATIENT =
            new AuthenticatedIdentity("u1", Roles.PATIENT, "csrf-u1", Instant.parse("2026-11-30T18:00:00Z"));

    private final List<String> verified = new ArrayList<>();

    private SecurityFilter filter(IdentityVerifier.Verification answer) {
        SecurityFilter f = new SecurityFilter();
        f.verifier = sessionId -> { verified.add(sessionId); return answer; };
        return f;
    }

    private SecurityFilter filter() {
        return filter(IdentityVerifier.Verification.authenticated(PATIENT));
    }

    @Test
    void publicHealthRoutesPassWithoutSession_fullRuntimePathShape() throws Exception {
        for (String path : List.of("/health", "health", "/health/database", "health/database", "/health/ingestion", "health/ingestion")) {
            TestCtx ctx = new TestCtx(path, "GET");
            filter().filter(ctx);
            assertFalse(ctx.aborted, "should be public: " + path);
        }
        assertTrue(verified.isEmpty(), "public routes must not call IAM");
    }

    @Test
    void identityRoutesNoLongerExistOnTheApiAndAreNotPublic() throws Exception {
        for (String path : List.of("/auth/login", "auth/signup", "/auth/logout", "/session")) {
            TestCtx ctx = new TestCtx(path, path.equals("/session") ? "GET" : "POST");
            filter().filter(ctx);
            assertTrue(ctx.aborted, "must require a session on the API: " + path);
            assertEquals(401, ctx.abortStatus);
        }
    }

    @Test
    void protectedRouteReturns401WithoutSession() throws Exception {
        for (String path : List.of("/patients", "me/measurements", "/me/device", "/admin/accounts")) {
            TestCtx ctx = new TestCtx(path, "GET");
            filter().filter(ctx);
            assertTrue(ctx.aborted, "should be protected: " + path);
            assertEquals(401, ctx.abortStatus);
            assertTrue(String.valueOf(ctx.abortEntity).contains("\"error\":\"unauthorized\""));
        }
        assertTrue(verified.isEmpty(), "no cookie means no IAM call");
    }

    @Test
    void doesNotPubliclyMatchSimilarOrTraversalPaths() throws Exception {
        for (String path : List.of("/healthXYZ", "healthXYZ", "/health/../admin", "health/../admin",
                "/health/database/extra")) {
            TestCtx ctx = new TestCtx(path, "GET");
            filter().filter(ctx);
            assertTrue(ctx.aborted, "must not be public: " + path);
            assertEquals(401, ctx.abortStatus);
        }
        TestCtx postHealth = new TestCtx("/health", "POST");
        filter().filter(postHealth);
        assertEquals(401, postHealth.abortStatus);
    }

    @Test
    void validSessionAttachesTheIamIdentity() throws Exception {
        TestCtx ctx = new TestCtx("/me/measurements", "GET").cookie("session-1");
        filter().filter(ctx);
        assertFalse(ctx.aborted);
        assertEquals(PATIENT, ctx.getProperty(SecurityFilter.IDENTITY_ATTR));
        assertEquals(List.of("session-1"), verified);
    }

    @Test
    void inactiveSessionIsUnauthorized() throws Exception {
        TestCtx ctx = new TestCtx("/me/measurements", "GET").cookie("expired");
        filter(IdentityVerifier.Verification.unauthenticated()).filter(ctx);
        assertEquals(401, ctx.abortStatus);
        assertNull(ctx.getProperty(SecurityFilter.IDENTITY_ATTR));
    }

    @Test
    void unreachableIamFailsClosedWith503() throws Exception {
        TestCtx ctx = new TestCtx("/patients", "GET").cookie("session-1");
        filter(IdentityVerifier.Verification.unavailable()).filter(ctx);
        assertEquals(503, ctx.abortStatus);
        assertTrue(String.valueOf(ctx.abortEntity).contains("identity_unavailable"));
        assertNull(ctx.getProperty(SecurityFilter.IDENTITY_ATTR));
    }

    @Test
    void stateChangingRequestsRequireTheSessionCsrfToken() throws Exception {
        String path = "/patients/p1/alerts/a1/acknowledgements";
        TestCtx missing = new TestCtx(path, "POST").cookie("session-1");
        filter().filter(missing);
        assertEquals(403, missing.abortStatus);

        TestCtx wrong = new TestCtx(path, "POST").cookie("session-1");
        wrong.headers.putSingle("X-CSRF-Token", "csrf-other");
        filter().filter(wrong);
        assertEquals(403, wrong.abortStatus);

        TestCtx ok = new TestCtx(path, "POST").cookie("session-1");
        ok.headers.putSingle("X-CSRF-Token", "csrf-u1");
        filter().filter(ok);
        assertFalse(ok.aborted);
    }

    static class TestCtx implements ContainerRequestContext {
        boolean aborted; int abortStatus; Object abortEntity; final String path; final String method;
        final Map<String, Cookie> cookies = new HashMap<>(); final Map<String, Object> props = new HashMap<>();
        final MultivaluedHashMap<String, String> headers = new MultivaluedHashMap<>();
        final MultivaluedHashMap<String, String> pathParameters = new MultivaluedHashMap<>();
        TestCtx(String path, String method){ this.path=path; this.method=method; }
        TestCtx cookie(String value){ cookies.put("SMARTCARE_SESSION", new Cookie("SMARTCARE_SESSION", value)); return this; }
        @Override public Object getProperty(String name){ return props.get(name); }
        @Override public Collection<String> getPropertyNames(){ return props.keySet(); }
        @Override public void setProperty(String name, Object object){ props.put(name, object); }
        @Override public void removeProperty(String name){ props.remove(name); }
        @Override public UriInfo getUriInfo(){ return new UriInfo(){
            @Override public String getPath(){ return path; }
            @Override public String getPath(boolean decode){ return path; }
            @Override public List<PathSegment> getPathSegments(){ return List.of(); }
            @Override public List<PathSegment> getPathSegments(boolean decode){ return List.of(); }
            @Override public URI getRequestUri(){ return URI.create("http://localhost/smartcare/api/"+path.replaceFirst("^/","")); }
            @Override public UriBuilder getRequestUriBuilder(){ return UriBuilder.fromUri(getRequestUri()); }
            @Override public URI getAbsolutePath(){ return getRequestUri(); }
            @Override public UriBuilder getAbsolutePathBuilder(){ return UriBuilder.fromUri(getAbsolutePath()); }
            @Override public URI getBaseUri(){ return URI.create("http://localhost/smartcare/api/"); }
            @Override public UriBuilder getBaseUriBuilder(){ return UriBuilder.fromUri(getBaseUri()); }
            @Override public MultivaluedMap<String,String> getPathParameters(){ return pathParameters; }
            @Override public MultivaluedMap<String,String> getPathParameters(boolean decode){ return pathParameters; }
            @Override public MultivaluedMap<String,String> getQueryParameters(){ return new MultivaluedHashMap<>(); }
            @Override public MultivaluedMap<String,String> getQueryParameters(boolean decode){ return new MultivaluedHashMap<>(); }
            @Override public List<String> getMatchedURIs(){ return List.of(); }
            @Override public List<String> getMatchedURIs(boolean decode){ return List.of(); }
            @Override public List<Object> getMatchedResources(){ return List.of(); }
            @Override public URI resolve(URI uri){ return uri; }
            @Override public URI relativize(URI uri){ return uri; }
            @Override public String getMatchedResourceTemplate() { return ""; }
        }; }
        @Override public void setRequestUri(URI requestUri){}
        @Override public void setRequestUri(URI baseUri, URI requestUri){}
        @Override public Request getRequest(){ return null; }
        @Override public String getMethod(){ return method; }
        @Override public void setMethod(String method){}
        @Override public MultivaluedMap<String,String> getHeaders(){ return headers; }
        @Override public String getHeaderString(String name){ return headers.getFirst(name); }
        @Override public Date getDate(){ return null; }
        @Override public Locale getLanguage(){ return null; }
        @Override public int getLength(){ return -1; }
        @Override public MediaType getMediaType(){ return null; }
        @Override public List<MediaType> getAcceptableMediaTypes(){ return List.of(MediaType.WILDCARD_TYPE); }
        @Override public List<Locale> getAcceptableLanguages(){ return List.of(); }
        @Override public Map<String,Cookie> getCookies(){ return cookies; }
        @Override public boolean hasEntity(){ return false; }
        @Override public InputStream getEntityStream(){ return InputStream.nullInputStream(); }
        @Override public void setEntityStream(InputStream input){}
        @Override public SecurityContext getSecurityContext(){ return null; }
        @Override public void setSecurityContext(SecurityContext context){}
        @Override public void abortWith(Response response){ aborted=true; abortStatus=response.getStatus(); abortEntity=response.getEntity(); }
        @Override public boolean containsHeaderString(String name, String valueSeparatorRegex, Predicate<String> valuePredicate) {
            String v = getHeaderString(name);
            if (v == null) return false;
            for (String p : v.split(valueSeparatorRegex == null ? "," : valueSeparatorRegex)) {
                if (valuePredicate.test(p.trim())) return true;
            }
            return false;
        }
    }
}
