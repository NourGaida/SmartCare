package com.smartcare.iam.web;

import com.mongodb.MongoException;
import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.SecurityContract;
import com.smartcare.core.security.ServiceTokenSource;
import com.smartcare.iam.session.IdentityService;
import jakarta.inject.Inject;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.logging.Logger;

/**
 * Private session introspection for the API WAR, contract v1
 * ({@code POST /iam/api/internal/v1/sessions/introspect}; the unversioned
 * {@code internal/sessions/introspect} stays as an alias for one release).
 *
 * <p>Who may call it:
 * <ul>
 *   <li>Two JVMs ({@code SMARTCARE_IAM_INTERNAL_PORT} set, 8081): only requests that arrived on
 *       that local port and carry no forwarding header. The edge never forwards this path
 *       (it answers 404), browser traffic reaches IAM on 8080 with X-Forwarded-* headers, and
 *       on 8080 X-Forwarded-Port could fake the port, which is why both checks are needed. The
 *       IAM WildFly configuration applies the same rules with Undertow filters.</li>
 *   <li>One JVM (no internal port): only loopback callers.</li>
 * </ul>
 * Callers must also present the service token: the current one, or the previous one while a
 * rotation is in progress ({@link ServiceTokenSource}).
 */
@Path("/internal")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class IntrospectionResource {

    static final String V1_PATH = "v1/sessions/introspect";
    static final String LEGACY_PATH = "sessions/introspect";
    static final List<String> FORWARDING_HEADERS = List.of(
            "X-Forwarded-For", "X-Forwarded-Host", "X-Forwarded-Port", "X-Forwarded-Proto", "Forwarded");
    private static final Logger LOG = Logger.getLogger(IntrospectionResource.class.getName());

    @Inject IdentityService identities;

    ServiceTokenSource serviceTokens = ServiceTokenSource.fromEnvironment(true);
    /** Local port of the internal listener; null in the one-JVM layout (loopback mode). */
    Integer internalPort = internalPort(System.getenv(SecurityContract.INTERNAL_PORT_ENV));

    @POST
    @Path(V1_PATH)
    public Response introspect(@HeaderParam(SecurityContract.SERVICE_TOKEN_HEADER) String token,
                               String body, @Context HttpServletRequest request) {
        return handle(token, body, request);
    }

    /** The pre-v1 path, for one release only (SecurityContract.LEGACY_INTROSPECTION_PATH). */
    @POST
    @Path(LEGACY_PATH)
    public Response introspectLegacy(@HeaderParam(SecurityContract.SERVICE_TOKEN_HEADER) String token,
                                     String body, @Context HttpServletRequest request) {
        return handle(token, body, request);
    }

    private Response handle(String token, String body, HttpServletRequest request) {
        if (!serviceTokens.isConfigured()) {
            return Responses.error(503, "introspection_disabled", "Service token is not configured.");
        }
        if (!callerAllowed(request)) {
            return Responses.error(404, "not_found", "Not found.");
        }
        if (!serviceTokens.matches(token)) {
            return Responses.error(401, "invalid_service_token", "Service authentication failed.");
        }
        String sessionId;
        try {
            JsonObject input = AuthResource.read(body);
            sessionId = input.getString(IdentityJson.SESSION_ID, "");
        } catch (JsonException | ClassCastException | IllegalStateException invalid) {
            return Responses.error(400, "invalid_request", "Expected {\"sessionId\": \"...\"}.");
        }
        try {
            return identities.resolve(sessionId)
                    .map(current -> Responses.json(200, IdentityJson.active(current.identity())))
                    .orElseGet(() -> Responses.json(200, IdentityJson.inactive()));
        } catch (MongoException e) {
            return Responses.error(503, "session_store_unavailable", "Session store unavailable.");
        }
    }

    boolean callerAllowed(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        if (internalPort != null) {
            return viaInternalListener(request, internalPort);
        }
        return isLoopback(request.getRemoteAddr());
    }

    static boolean viaInternalListener(HttpServletRequest request, int port) {
        if (request.getLocalPort() != port) {
            return false;
        }
        for (String header : FORWARDING_HEADERS) {
            if (request.getHeader(header) != null) {
                return false;
            }
        }
        return true;
    }

    /** Null when unset (one JVM); -1, which matches no request, when set but invalid. */
    static Integer internalPort(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            int port = Integer.parseInt(raw.trim());
            if (port > 0 && port < 65536) {
                return port;
            }
        } catch (NumberFormatException ignored) {
            // fall through: fail closed
        }
        LOG.severe(SecurityContract.INTERNAL_PORT_ENV + " is not a valid port; introspection refuses every caller.");
        return -1;
    }

    static boolean isLoopback(String address) {
        if (address == null || address.isBlank()) return false;
        try {
            // Literal addresses only: never trigger a DNS lookup for the remote address.
            if (!address.matches("[0-9a-fA-F:.%\\[\\]]+")) return false;
            return InetAddress.getByName(address.replace("[", "").replace("]", "")).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
