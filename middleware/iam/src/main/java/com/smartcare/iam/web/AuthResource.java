package com.smartcare.iam.web;

import com.mongodb.MongoException;
import com.smartcare.core.security.Csrf;
import com.smartcare.core.security.Roles;
import com.smartcare.core.security.SecurityContract;
import com.smartcare.iam.auth.AuthService;
import com.smartcare.iam.auth.LoginException;
import com.smartcare.iam.session.Session;
import com.smartcare.iam.session.SessionService;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;

import java.io.StringReader;
import java.util.Optional;

/** Public identity endpoints: {@code /iam/api/auth/signup}, {@code /login} and {@code /logout}. */
@Path("/auth")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class AuthResource {

    static final int MAX_BODY_CHARS = 4096;

    @Inject AuthService authService;
    @Inject SessionService sessionService;

    @POST
    @Path("/signup")
    public Response signup(String body) {
        try {
            JsonObject input = read(body);
            String id = authService.registerPatient(input.getString("name", null),
                    input.getString("email", null), input.getString("password", null));
            return Responses.json(201, Json.createObjectBuilder()
                    .add("userId", id).add("role", Roles.PATIENT).build().toString());
        } catch (JsonException | ClassCastException | IllegalStateException error) {
            return Responses.error(400, "invalid_request", "Enter your name, email and password.");
        } catch (LoginException error) {
            return Responses.error(error.status(), error.code(), error.getMessage());
        } catch (MongoException error) {
            return Responses.error(503, "signup_unavailable", "Registration is unavailable. Please try again.");
        }
    }

    @POST
    @Path("/login")
    public Response login(String body, @Context HttpServletRequest request) {
        String email = null;
        String password = null;
        try {
            JsonObject input = read(body);
            email = input.containsKey("email") && !input.isNull("email") ? input.getString("email") : null;
            password = input.containsKey("password") && !input.isNull("password") ? input.getString("password") : null;
        } catch (JsonException | ClassCastException | IllegalStateException ignored) {
            // Malformed input is treated as a failed login so it counts towards the rate limit.
        }
        try {
            String ip = request == null ? "unknown" : request.getRemoteAddr();
            Session session = authService.login(email, password, ip);
            String json = Json.createObjectBuilder()
                    .add("userId", session.userId())
                    .add("role", session.role())
                    .add("csrfToken", session.csrfToken()).build().toString();
            return Response.ok(json, MediaType.APPLICATION_JSON).header("Cache-Control", "no-store")
                    .cookie(cookie(session.sessionId(), (int) sessionService.cookieMaxAgeSeconds())).build();
        } catch (LoginException e) {
            return Responses.error(e.status(), e.code(), e.getMessage());
        } catch (MongoException e) {
            return Responses.error(503, "login_unavailable", "Sign-in is unavailable. Please try again.");
        }
    }

    /** Requires the session cookie and its CSRF token, then deletes the server-side session. */
    @POST
    @Path("/logout")
    public Response logout(@CookieParam(SecurityContract.SESSION_COOKIE) String sessionId,
                           @HeaderParam(SecurityContract.CSRF_HEADER) String csrfToken) {
        Optional<Session> session = sessionService.load(sessionId);
        if (session.isEmpty()) {
            return Response.status(401).type(MediaType.APPLICATION_JSON)
                    .entity(Json.createObjectBuilder().add("error", "unauthorized")
                            .add("message", "Not authenticated").build().toString())
                    .cookie(cookie("", 0)).build();
        }
        if (!Csrf.matches(session.get().csrfToken(), csrfToken)) {
            return Responses.error(403, "csrf_invalid", "Invalid or missing CSRF token");
        }
        authService.logout(sessionId);
        return Response.noContent().header("Cache-Control", "no-store").cookie(cookie("", 0)).build();
    }

    static JsonObject read(String body) {
        if (body == null || body.isBlank() || body.length() > MAX_BODY_CHARS) {
            throw new JsonException("Invalid request body");
        }
        try (JsonReader reader = Json.createReader(new StringReader(body))) {
            return reader.readObject();
        }
    }

    private NewCookie cookie(String value, int maxAge) {
        return new NewCookie.Builder(SecurityContract.SESSION_COOKIE)
                .value(value)
                .path("/")
                .httpOnly(true)
                .secure(sessionService.settings().secureCookie())
                .sameSite(NewCookie.SameSite.STRICT)
                .maxAge(maxAge)
                .build();
    }
}
