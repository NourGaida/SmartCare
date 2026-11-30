package com.smartcare.iam.web;

import com.mongodb.MongoException;
import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.SecurityContract;
import com.smartcare.core.security.ServiceToken;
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

/**
 * Private session introspection for the API WAR ({@code POST /iam/api/internal/sessions/introspect}).
 * Callers must present the shared service token and, unless
 * {@code SMARTCARE_INTROSPECTION_LOOPBACK_ONLY=false}, connect from the loopback interface.
 * The WildFly configuration additionally blocks this path for non-local clients.
 */
@Path("/" + SecurityContract.INTROSPECTION_PATH)
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class IntrospectionResource {

    @Inject IdentityService identities;


    ServiceToken serviceToken = ServiceToken.fromEnvironment();
    boolean loopbackOnly = !"false".equalsIgnoreCase(System.getenv("SMARTCARE_INTROSPECTION_LOOPBACK_ONLY"));

    @POST
    public Response introspect(@HeaderParam(SecurityContract.SERVICE_TOKEN_HEADER) String token,
                               String body, @Context HttpServletRequest request) {
        if (!serviceToken.isConfigured()) {
            return Responses.error(503, "introspection_disabled", "Service token is not configured.");
        }
        if (loopbackOnly && !isLoopback(request == null ? null : request.getRemoteAddr())) {
            return Responses.error(404, "not_found", "Not found.");
        }
        if (!serviceToken.matches(token)) {
            return Responses.error(401, "invalid_service_token", "Service authentication failed.");
        }
        String sessionId;
        try {
            JsonObject input = AuthResource.read(body);
            sessionId = input.getString("sessionId", "");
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
