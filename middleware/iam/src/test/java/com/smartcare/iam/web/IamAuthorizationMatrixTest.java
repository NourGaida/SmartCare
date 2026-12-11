package com.smartcare.iam.web;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.smartcare.core.audit.AuditCollection;
import com.smartcare.core.persistence.MongoProvider;
import com.smartcare.core.security.Roles;
import com.smartcare.core.security.SecurityContract;
import com.smartcare.core.security.ServiceTokenSource;
import com.smartcare.core.web.RequestContext;
import com.smartcare.iam.audit.AuditTrail;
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
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * TASK 04 Phases C and D: every IAM route of {@link IamAuthorizationMatrix} against MongoDB
 * (CI-ONLY on the low-power laptop). The resource methods are called by reflection with their
 * cookie, header, body and remote-address parameters bound by name, as RESTEasy does, inside a
 * request context with a new request ID, as RequestIdFilter opens. Each case also checks the
 * audit events written under that request ID. Every case is printed as a {@code TASK04-MATRIX}
 * line, and every failing case is reported at the end.
 */
class IamAuthorizationMatrixTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final String REMOTE = "203.0.113.7";
    private static final String SERVICE_TOKEN = "matrix-service-token-0123456789abcdef0123456789abcdef";
    private static final List<String> A = List.of("patient-a", "patient-a@smartcare.invalid", "Alice Matrix");
    private static final List<String> B = List.of("patient-b", "patient-b@smartcare.invalid", "Bruno Matrix");
    private static final String ANY = "<any account>";
    // A low count keeps the matrix fast; seed and login use the same one, so no hash is upgraded.
    private static final int TEST_ITERATIONS = 2_000;

    private static MongoClient client;
    private static MongoDatabase database;

    private final List<String> lines = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private final Set<String> covered = new LinkedHashSet<>();
    private final Map<Class<?>, Object> resources = new HashMap<>();
    private final List<String> secrets = new ArrayList<>(List.of("matrix-password", "not-the-password", SERVICE_TOKEN,
            "new.patient@smartcare.invalid", "escalate@smartcare.invalid", A.get(1), B.get(1), A.get(2), B.get(2)));
    private Map<String, Method> routes;
    private UserRepository users;
    private AuditTrail audit;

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

    /** The one audit event a case must write; {@code target} {@value #ANY} accepts any account ID. */
    record Audit(String action, String actor, String target) {
    }

    record Result(int status, String body, String requestId) {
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
        Session a = session(sessions, "patient-a");
        Session b = session(sessions, "patient-b");
        Session leaving = session(sessions, "patient-a");

        String signup = "POST auth/signup";
        expect(signup, "anonymous, new patient", Req.anonymous()
                .body(signupBody("New Patient", "new.patient@smartcare.invalid", null)), 201, "\"role\":\"PATIENT\"", both(),
                new Audit(AuditTrail.SIGNUP, null, ANY));
        expect(signup, "anonymous, body asks for ADMIN and B's userId", Req.anonymous()
                .body(signupBody("Escalating Patient", "escalate@smartcare.invalid", "patient-b")), 201, "\"role\":\"PATIENT\"",
                both(), new Audit(AuditTrail.SIGNUP, null, ANY));
        assertEquals(Roles.PATIENT, users.findByEmail("escalate@smartcare.invalid").orElseThrow().getString("role"));
        expect(signup, "anonymous, A's email already registered", Req.anonymous()
                .body(signupBody("Copy Of A", A.get(1), null)), 409, null, both(), new Audit(AuditTrail.SIGNUP, null, null));
        expect(signup, "anonymous, body is not JSON", Req.anonymous().body("{"), 400, null, both(),
                new Audit(AuditTrail.SIGNUP, null, null));

        String login = "POST auth/login";
        expect(login, "A's email, wrong password", Req.anonymous()
                .body("{\"email\":\"" + A.get(1) + "\",\"password\":\"not-the-password\"}"), 401, null, both(),
                new Audit(AuditTrail.LOGIN_FAILURE, null, A.get(0)));
        expect(login, "A's credentials", Req.anonymous()
                .body("{\"email\":\"" + A.get(1) + "\",\"password\":\"matrix-password-a\"}"), 200, A.get(0), B,
                new Audit(AuditTrail.LOGIN_SUCCESS, A.get(0), A.get(0)));
        expect(login, "A's credentials, body asks for B's userId and ADMIN", Req.anonymous()
                .body("{\"email\":\"" + A.get(1) + "\",\"password\":\"matrix-password-a\",\"userId\":\"patient-b\",\"role\":\"ADMIN\"}"),
                200, "\"role\":\"PATIENT\"", B, new Audit(AuditTrail.LOGIN_SUCCESS, A.get(0), A.get(0)));

        String session = "GET session";
        expect(session, "anonymous", Req.anonymous(), 401, null, both(), null);
        expect(session, "unknown session", Req.anonymous().session("not-a-session"), 401, null, both(), null);
        expect(session, "patient A", Req.anonymous().session(a.sessionId()), 200, A.get(0), with(B, b.csrfToken()), null);
        expect(session, "patient B", Req.anonymous().session(b.sessionId()), 200, B.get(0), with(A, a.csrfToken()), null);

        String asksForA = "{\"sessionId\":\"" + a.sessionId() + "\"}";
        for (String introspect : List.of("POST internal/v1/sessions/introspect", "POST internal/sessions/introspect")) {
            expect(introspect, "anonymous, no service token", Req.anonymous().body(asksForA), 401, null, both(), null);
            expect(introspect, "wrong service token", Req.anonymous().body(asksForA)
                    .header(SecurityContract.SERVICE_TOKEN_HEADER, "wrong-" + SERVICE_TOKEN), 401, null, both(), null);
            expect(introspect, "A's session cookie, no service token", Req.anonymous().session(a.sessionId()).body(asksForA),
                    401, null, both(), null);
            expect(introspect, "service token from a non-loopback address", Req.anonymous().body(asksForA).from(REMOTE)
                    .header(SecurityContract.SERVICE_TOKEN_HEADER, SERVICE_TOKEN), 404, null, both(), null);
            expect(introspect, "service token, A's session", Req.anonymous().body(asksForA)
                    .header(SecurityContract.SERVICE_TOKEN_HEADER, SERVICE_TOKEN), 200, A.get(0), B, null);
            expect(introspect, "service token, unknown session", Req.anonymous().body("{\"sessionId\":\"not-a-session\"}")
                    .header(SecurityContract.SERVICE_TOKEN_HEADER, SERVICE_TOKEN), 200, "\"active\":false", both(), null);
        }

        expect("GET health", "anonymous", Req.anonymous(), 200, null, both(), null);
        expect("GET health/ready", "anonymous", Req.anonymous(), 200, null, both(), null);

        String logout = "POST auth/logout";
        expect(logout, "anonymous", Req.anonymous(), 401, null, both(), new Audit(AuditTrail.LOGOUT, null, null));
        expect(logout, "unknown session", Req.anonymous().session("not-a-session")
                .header(SecurityContract.CSRF_HEADER, a.csrfToken()), 401, null, both(), new Audit(AuditTrail.LOGOUT, null, null));
        expect(logout, "A's session, no CSRF header", Req.anonymous().session(leaving.sessionId()), 403, null, both(),
                new Audit(AuditTrail.LOGOUT, A.get(0), A.get(0)));
        expect(logout, "A's session, B's CSRF token", Req.anonymous().session(leaving.sessionId())
                .header(SecurityContract.CSRF_HEADER, b.csrfToken()), 403, null, both(),
                new Audit(AuditTrail.LOGOUT, A.get(0), A.get(0)));
        expect(logout, "A's session, its own CSRF token", Req.anonymous().session(leaving.sessionId())
                .header(SecurityContract.CSRF_HEADER, leaving.csrfToken()), 204, null, both(),
                new Audit(AuditTrail.LOGOUT, A.get(0), A.get(0)));
        expect(session, "after logout, the ended session", Req.anonymous().session(leaving.sessionId()), 401, null, both(), null);
        expect(session, "after logout, A's other session", Req.anonymous().session(a.sessionId()), 200, A.get(0), B, null);
        expect(session, "after logout, B's session", Req.anonymous().session(b.sessionId()), 200, B.get(0), A, null);

        assertEquals(IamAuthorizationMatrix.ROUTES.keySet(), covered, "Every IAM route needs at least one case.");
        checkStoredEvents();
        lines.forEach(line -> System.out.println("TASK04-MATRIX | " + line));
        System.out.println("TASK04-MATRIX-SUMMARY iam routes=" + IamAuthorizationMatrix.ROUTES.size()
                + " cases=" + lines.size() + " failures=" + failures.size()
                + " auditEvents=" + database.getCollection(AuditCollection.NAME).countDocuments());
        if (!failures.isEmpty()) {
            fail(failures.size() + " authorization case(s) failed:\n" + String.join("\n", failures));
        }
    }

    @Test
    void anAuditFailureFailsSignupLoginAndLogoutButNotARefusal() {
        SessionService sessions = seed();
        MongoClient closed = MongoClients.create("mongodb://localhost:27017");
        closed.close();
        AuditTrail broken = new AuditTrail(closed.getDatabase(database.getName()));
        wire(sessions, broken);
        long sessionsBefore = database.getCollection("sessions").countDocuments();

        Result login = send("POST auth/login", Req.anonymous()
                .body("{\"email\":\"" + A.get(1) + "\",\"password\":\"matrix-password-a\"}"));
        assertEquals(503, login.status());
        assertTrue(login.body().contains("audit_unavailable"), login.body());
        assertEquals(sessionsBefore, database.getCollection("sessions").countDocuments(), "a session without an audit event");

        Result refused = send("POST auth/login", Req.anonymous()
                .body("{\"email\":\"" + A.get(1) + "\",\"password\":\"not-the-password\"}"));
        assertEquals(401, refused.status(), "a failed login answers as usual when its event cannot be written");

        Result signup = send("POST auth/signup", Req.anonymous()
                .body(signupBody("Unaudited Patient", "unaudited@smartcare.invalid", null)));
        assertEquals(503, signup.status());
        assertTrue(users.findByEmail("unaudited@smartcare.invalid").isEmpty(), "an account without an audit event");

        Session leaving = sessions.create("patient-a", Roles.PATIENT);
        Result logout = send("POST auth/logout", Req.anonymous().session(leaving.sessionId())
                .header(SecurityContract.CSRF_HEADER, leaving.csrfToken()));
        assertEquals(503, logout.status());
        assertTrue(sessions.load(leaving.sessionId()).isPresent(), "a logout without an audit event");

        assertEquals(4, broken.failures());
        assertEquals(0, database.getCollection(AuditCollection.NAME).countDocuments());
    }

    private void expect(String route, String name, Req request, int status, String present, List<String> absent,
                        Audit expected) {
        covered.add(route);
        Result result = send(route, request);
        List<String> problems = new ArrayList<>();
        if (result.status() != status) problems.add("status " + result.status());
        if (present != null && !result.body().contains(present)) problems.add("missing " + present);
        for (String marker : absent) {
            if (result.body().contains(marker)) problems.add("leaks " + marker);
        }
        List<Document> events = database.getCollection(AuditCollection.NAME)
                .find(new Document("requestId", result.requestId())).into(new ArrayList<>());
        if (events.size() != (expected == null ? 0 : 1)) {
            problems.add(events.size() + " audit events instead of " + (expected == null ? 0 : 1));
        } else if (expected != null) {
            Document event = events.get(0);
            String target = event.get("target", Document.class).getString("id");
            if (!expected.action().equals(event.getString("action"))) problems.add("audit action " + event.getString("action"));
            if (event.getInteger("status") != result.status()) problems.add("audit status " + event.getInteger("status"));
            if (!Objects.equals(expected.actor(), event.get("actor", Document.class).getString("userId"))) {
                problems.add("audit actor " + event.get("actor", Document.class).getString("userId"));
            }
            if (ANY.equals(expected.target()) ? target == null : !Objects.equals(expected.target(), target)) {
                problems.add("audit target " + target);
            }
            if (!"iam".equals(event.getString("service"))) problems.add("audit service " + event.getString("service"));
        }
        String line = "iam " + route + " | " + name + " | expected " + status + " | got " + result.status()
                + " | audit events " + events.size() + " | "
                + (problems.isEmpty() ? "pass" : "FAIL " + String.join(", ", problems));
        lines.add(line);
        if (!problems.isEmpty()) failures.add(line + " | body " + result.body());
    }

    /** Every stored event holds the schema fields only: no email, password, session ID or token. */
    private void checkStoredEvents() {
        for (Document event : database.getCollection(AuditCollection.NAME).find()) {
            assertEquals(Set.copyOf(AuditCollection.FIELDS), event.keySet(), "fields of " + event.toJson());
            assertEquals(Set.of("userId", "role"), event.get("actor", Document.class).keySet());
            assertEquals(Set.of("type", "id", "patientId"), event.get("target", Document.class).keySet());
            for (String secret : secrets) {
                assertFalse(event.toJson().contains(secret), secret + " stored in " + event.toJson());
            }
        }
        assertEquals(0, audit.failures(), "audit writes failed");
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
        String requestId = UUID.randomUUID().toString();
        try (RequestContext.Scope scope = RequestContext.open(requestId, null)) {
            Response response = (Response) method.invoke(resources.get(method.getDeclaringClass()), arguments);
            Object entity = response.getEntity();
            return new Result(response.getStatus(), entity == null ? "" : entity.toString(), requestId);
        } catch (InvocationTargetException e) {
            return new Result(500, String.valueOf(e.getCause()), requestId);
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

    private Session session(SessionService sessions, String userId) {
        Session session = sessions.create(userId, Roles.PATIENT);
        secrets.add(session.sessionId());
        secrets.add(session.csrfToken());
        return session;
    }

    private SessionService seed() {
        database.drop();
        new IdentitySchemaInitializer(database).initialize();
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher(TEST_ITERATIONS);
        users = new UserRepository(database);
        user(A, Roles.PATIENT, hasher.hash("matrix-password-a"));
        user(B, Roles.PATIENT, hasher.hash("matrix-password-b"));
        user(List.of("prof-p", "prof-p@smartcare.invalid", "Professional P"), Roles.PROFESSIONAL, hasher.hash("matrix-password-p"));
        SessionService sessions = new SessionService(new SessionRepository(database), SessionSettings.defaults());
        audit = new AuditTrail(database);
        wire(sessions, audit);
        routes = RouteCatalog.discover(AuthResource.class);
        return sessions;
    }

    /** The IAM resources over the seeded database, writing to {@code trail}. */
    private void wire(SessionService sessions, AuditTrail trail) {
        MongoProvider provider = new MongoProvider() {
            @Override public MongoDatabase database() { return database; }
        };
        IdentityService identities = new IdentityService(sessions, users);
        AuthResource auth = new AuthResource();
        auth.authService = new AuthService(users, new LoginAttemptRepository(database), new Pbkdf2PasswordHasher(TEST_ITERATIONS),
                sessions, trail);
        auth.sessionService = sessions;
        auth.audit = trail;
        SessionResource session = new SessionResource();
        session.identities = identities;
        HealthResource health = new HealthResource();
        health.mongo = provider;
        health.schema = new IdentitySchemaInitializer(database);
        IntrospectionResource introspection = new IntrospectionResource();
        introspection.identities = identities;
        introspection.serviceTokens = ServiceTokenSource.fixed(SERVICE_TOKEN, null);
        introspection.internalPort = null; // one-JVM rule here; the two-JVM rule is in IntrospectionResourceTest
        for (Object resource : List.of(auth, session, health, introspection)) {
            resources.put(resource.getClass(), resource);
        }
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
