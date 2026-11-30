package com.smartcare.iam.web;

import com.mongodb.MongoException;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.SecurityContract;
import com.smartcare.iam.session.IdentityService;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** {@code GET /iam/api/session}: the browser's current identity and CSRF token. */
@Path("/session")
@Produces(MediaType.APPLICATION_JSON)
public class SessionResource {

    @Inject IdentityService identities;

    @GET
    public Response me(@CookieParam(SecurityContract.SESSION_COOKIE) String sessionId) {
        try {
            var current = identities.resolve(sessionId);
            if (current.isEmpty()) return Responses.error(401, "unauthorized", "Not authenticated");
            AuthenticatedIdentity identity = current.get().identity();
            var json = Json.createObjectBuilder()
                    .add("userId", identity.userId())
                    .add("role", identity.role())
                    .add("csrfToken", identity.csrfToken())
                    .add("expiresAt", identity.expiresAt().toString());
            if (current.get().displayName() != null) json.add("displayName", current.get().displayName());
            return Responses.json(200, json.build().toString());
        } catch (MongoException e) {
            return Responses.error(503, "session_unavailable", "Sessions are unavailable. Please try again.");
        }
    }
}
