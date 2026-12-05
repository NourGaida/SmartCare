package com.smartcare.iam.web;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.security.Roles;
import com.smartcare.core.security.SecurityContract;
import com.smartcare.core.security.ServiceToken;
import com.smartcare.iam.auth.AuthService;
import com.smartcare.iam.auth.Pbkdf2PasswordHasher;
import com.smartcare.iam.persistence.IdentitySchemaInitializer;
import com.smartcare.iam.persistence.LoginAttemptRepository;
import com.smartcare.iam.persistence.SessionRepository;
import com.smartcare.iam.persistence.UserRepository;
import com.smartcare.iam.session.IdentityService;
import com.smartcare.iam.session.Session;
import com.smartcare.iam.session.SessionService;
import com.smartcare.iam.session.SessionSettings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * TASK 04 Phase C: every IAM route of {@link IamAuthorizationMatrix} against MongoDB (CI-ONLY on
 * the low-power laptop). The resource methods are called by reflection with their cookie,
 * header, body and remote-address parameters bound by name, as RESTEasy does. Every case is
 * printed as a {@code TASK04-MATRIX} line, and every failing case is reported at the end.
 */
class IamAuthorizationMatrixTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final String REMOTE = "203.0.113.7";
    private static final String SERVICE_TOKEN = "matrix-service-token-0123456789abcdef0123456789abcdef";
    private static final List<String> A = List.of("patient-a", "patient-a@smartcare.invalid", "Alice Matrix");
    private static final List<String> B = List.of("patient-b", "patient-b@smartcare.invalid", "Bruno Matrix");

    private static MongoClient client;
    private static MongoDatabase database;

    private final List<String> lines = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private final Set<String> covered = new LinkedHashSet<>();
    private final Map<Class<?>, Object> resources = new HashMap<>();
    private Map<String, Method> routes;
    private UserRepository users;

    /** One request: session cookie, headers, remote address and body. */
    record Req(String sessionId, Map<String, String> headers, String remoteAddress, String body) {
        static Req anonymous() {
            return new Req(null, Map.of(), LOOPBACK, null);
        }

        Req session(String id) {
            return new Req(id, headers, remoteAddress, body);
        }

        Req header(String name, String value) {
            Map<String, String> next = new HashMap<>(headers);
            next.put(name, value);
            return new Req(sessionId, Map.copyOf(next), remoteAddress, body);
        }

        Req from(String address) {
            return new Req(sessionId, headers, address, body);
        }

        Req body(String json) {
            return new Req(sessionId, headers, remoteAddress, json);
        }
    }

    record Result(int status, String body) {
    }

    @BeforeAll
    static void connect() {
        client = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://localhost:27017"))
                .applyToClusterSettings(settings -> settings.serverSelectionTimeout(2, TimeUnit.SECONDS)).build());
        try {
            client.getDatabase("admin").runCommand(new Document("ping", 1));
        } catch (RuntimeException error) {
            Assumptions.abort("MongoDB not reachable at localhost:27017");
        }
        database = client.getDatabase("smartcare_test_iam_matrix_" + UUID.randomUUID().toString().replace("-", ""));
    }

    @AfterAll
    static void close() {
        try {
            if (database != null) database.drop();
        } finally {
            if (client != null) client.close();
        }
    }

    @Test
    void everyRouteEnforcesItsAccessRule() {
        SessionService sessions = seed();
        Session a = sessions.create("patient-a", Roles.PATIENT);
        Session b = sessions.create("patient-b", Roles.PATIENT);
        Session leaving = sessions.create("patient-a", Roles.PATIENT);

        String signup = "POST auth/signup";
        expect(signup, "anonymous, new patient", Req.anonymous()
                .body(signupBody("New Patient", "new.patient@smartcare.invalid", null)), 201, "\"role\":\"PATIENT\"", both());
        expect(signup, "anonymous, body asks for ADMIN and B's userId", Req.anonymous()
                .body(signupBody("Escalating Patient", "escalate@smartcare.invalid", "patient-b")), 201, "\"role\":\"PATIENT\"", both());
        assertEquals(Roles.PATIENT, users.findByEmail("escalate@smartcare.invalid").orElseThrow().getString("role"));
        expect(signup, "anonymous, A's email already registered", Req.anonymous()
                .body(signupBody("Copy Of A", A.get(1), null)), 409, null, both());

        String login = "POST auth/login";
        expect(login, "A's email, wrong password", Req.anonymous()
                .body("{\"email\":\"" + A.get(1) + "\",\"password\":\"not-the-password\"}"), 401, null, both());
        expect(login, "A's credentials", Req.anonymous()
                .body("{\"email\":\"" + A.get(1) + "\",\"password\":\"matrix-password-a\"}"), 200, A.get(0), B);
        expect(login, "A's credentials, body asks for B's userId and ADMIN", Req.anonymous()
                .body("{\"email\":\"" + A.get(1) + "\",\"password\":\"matrix-password-a\",\"userId\":\"patient-b\",\"role\":\"ADMIN\"}"),
                200, "\"role\":\"PATIENT\"", B);

        String session = "GET session";
        expect(session, "anonymous", Req.anonymous(), 401, null, both());
        expect(session, "unknown session", Req.anonymous().session("not-a-session"), 401, null, both());
        expect(session, "patient A", Req.anonymous().session(a.sessionId()), 200, A.get(0), with(B, b.csrfToken()));
        expect(session, "patient B", Req.anonymous().session(b.sessionId()), 200, B.get(0), with(A, a.csrfToken()));

        String introspect = "POST internal/sessions/introspect";
        String asksForA = "{\"sessionId\":\"" + a.sessionId() + "\"}";
        expect(introspect, "anonymous, no service token", Req.anonymous().body(asksForA), 401, null, both());
        expect(introspect, "wrong service token", Req.anonymous().body(asksForA)
                .header(SecurityContract.SERVICE_TOKEN_HEADER, "wrong-" + SERVICE_TOKEN), 401, null, both());
        expect(introspect, "A's session cookie, no service token", Req.anonymous().session(a.sessionId()).body(asksForA),
                401, null, both());
        expect(introspect, "service token from a non-loopback address", Req.anonymous().body(asksForA).from(REMOTE)
                .header(SecurityContract.SERVICE_TOKEN_HEADER, SERVICE_TOKEN), 404, null, both());
        expect(introspect, "service token, A's session", Req.anonymous().body(asksForA)
                .header(SecurityContract.SERVICE_TOKEN_HEADER, SERVICE_TOKEN), 200, A.get(0), B);
        expect(introspect, "service token, unknown session", Req.anonymous().body("{\"sessionId\":\"not-a-session\"}")
                .header(SecurityContract.SERVICE_TOKEN_HEADER, SERVICE_TOKEN), 200, "\"active\":false", both());

        expect("GET health", "anonymous", Req.anonymous(), 200, null, both());
        expect("GET health/ready", "anonymous", Req.anonymous(), 200, null, both());

        String logout = "POST auth/logout";
        expect(logout, "anonymous", Req.anonymous(), 401, null, both());
        expect(logout, "unknown session", Req.anonymous().session("not-a-session")
                .header(SecurityContract.CSRF_HEADER, a.csrfToken()), 401, null, both());
        expect(logout, "A's session, no CSRF header", Req.anonymous().session(leaving.sessionId()), 403, null, both());
        expect(logout, "A's session, B's CSRF token", Req.anonymous().session(leaving.sessionId())
                .header(SecurityContract.CSRF_HEADER, b.csrfToken()), 403, null, both());
        expect(logout, "A's session, its own CSRF token", Req.anonymous().session(leaving.sessionId())
                .header(SecurityContract.CSRF_HEADER, leaving.csrfToken()), 204, null, both());
        expect(session, "after logout, the ended session", Req.anonymous().session(leaving.sessionId()), 401, null, both());
        expect(session, "after logout, A's other session", Req.anonymous().session(a.sessionId()), 200, A.get(0), B);
        expect(session, "after logout, B's session", Req.anonymous().session(b.sessionId()), 200, B.get(0), A);

        assertEquals(IamAuthorizationMatrix.ROUTES.keySet(), covered, "Every IAM route needs at least one case.");
        lines.forEach(line -> System.out.println("TASK04-MATRIX | " + line));
        System.out.println("TASK04-MATRIX-SUMMARY iam routes=" + IamAuthorizationMatrix.ROUTES.size()
                + " cases=" + lines.size() + " failures=" + failures.size());
        if (!failures.isEmpty()) {
            fail(failures.size() + " authorization case(s) failed:\n" + String.join("\n", failures));
        }
    }

    private void expect(String route, String name, Req request, int status, String present, List<String> absent) {
        covered.add(route);
        Result result = send(route, request);
        List<String> problems = new ArrayList<>();
        if (result.status() != status) problems.add("status " + result.status());
        if (present != null && !result.body().contains(present)) problems.add("missing " + present);
        for (String marker : absent) {
            if (result.body().contains(marker)) problems.add("leaks " + marker);
        }
        String line = "iam " + route + " | " + name + " | expected " + status + " | got " + result.status() + " | "
                + (problems.isEmpty() ? "pass" : "FAIL " + String.join(", ", problems));
        lines.add(line);
        if (!problems.isEmpty()) failures.add(line + " | body " + result.body());
    }

    private Result send(String route, Req request) {
        Method method = routes.get(route);
        if (method == null) {
            throw new IllegalStateException("No such route in the code: " + route);
        }
        Parameter[] parameters = method.getParameters();
        Object[] arguments = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            Parameter parameter = parameters[i];
            if (parameter.getAnnotation(CookieParam.class) instanceof CookieParam cookie
                    && SecurityContract.SESSION_COOKIE.equals(cookie.value())) {
                arguments[i] = request.sessionId();
            } else if (parameter.getAnnotation(HeaderParam.class) instanceof HeaderParam header) {
                arguments[i] = request.headers().get(header.value());
            } else if (parameter.isAnnotationPresent(Context.class) && parameter.getType() == HttpServletRequest.class) {
                arguments[i] = servletRequest(request.remoteAddress());
            } else if (parameter.getType() == String.class && parameter.getAnnotations().length == 0) {
                arguments[i] = request.body();
            } else {
                throw new IllegalStateException("The matrix cannot bind " + parameter + " of " + method);
            }
        }
        try {
            Response response = (Response) method.invoke(resources.get(method.getDeclaringClass()), arguments);
            Object entity = response.getEntity();
            return new Result(response.getStatus(), entity == null ? "" : entity.toString());
        } catch (InvocationTargetException e) {
            return new Result(500, String.valueOf(e.getCause()));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServletRequest servletRequest(String remoteAddress) {
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getRemoteAddr" -> remoteAddress;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "matrix request from " + remoteAddress;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private SessionService seed() {
        MongoProvider provider = new MongoProvider() {
            @Override public MongoDatabase database() { return database; }
        };
        IdentitySchemaInitializer schema = new IdentitySchemaInitializer(database);
        schema.initialize();
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher();
        users = new UserRepository(database);
        user(A, Roles.PATIENT, hasher.hash("matrix-password-a"));
        user(B, Roles.PATIENT, hasher.hash("matrix-password-b"));
        user(List.of("prof-p", "prof-p@smartcare.invalid", "Professional P"), Roles.PROFESSIONAL, hasher.hash("matrix-password-p"));
        SessionService sessions = new SessionService(new SessionRepository(database), SessionSettings.defaults());
        IdentityService identities = new IdentityService(sessions, users);

        AuthResource auth = new AuthResource();
        auth.authService = new AuthService(users, new LoginAttemptRepository(database), hasher, sessions);
        auth.sessionService = sessions;
        SessionResource session = new SessionResource();
        session.identities = identities;
        HealthResource health = new HealthResource();
        health.mongo = provider;
        health.schema = schema;
        IntrospectionResource introspection = new IntrospectionResource();
        introspection.identities = identities;
        introspection.serviceToken = ServiceToken.of(SERVICE_TOKEN);
        introspection.loopbackOnly = true;
        for (Object resource : List.of(auth, session, health, introspection)) {
            resources.put(resource.getClass(), resource);
        }
        routes = RouteCatalog.discover(AuthResource.class);
        return sessions;
    }

    private void user(List<String> who, String role, String passwordHash) {
        users.insert(new Document("userId", who.get(0)).append("email", who.get(1)).append("displayName", who.get(2))
                .append("passwordHash", passwordHash).append("role", role).append("active", true)
                .append("createdAt", new Date()));
    }

    private static String signupBody(String name, String email, String userId) {
        return "{\"name\":\"" + name + "\",\"email\":\"" + email + "\",\"password\":\"matrix-password-new\""
                + (userId == null ? "" : ",\"userId\":\"" + userId + "\",\"role\":\"ADMIN\"") + "}";
    }

    private static List<String> both() {
        List<String> markers = new ArrayList<>(A);
        markers.addAll(B);
        return markers;
    }

    private static List<String> with(List<String> markers, String extra) {
        List<String> all = new ArrayList<>(markers);
        all.add(extra);
        return all;
    }
}
