package com.smartcare.api.security;

import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.SecurityContract;
import com.smartcare.core.security.ServiceToken;
import com.smartcare.core.security.ServiceTokenSource;
import com.smartcare.core.web.RequestContext;
import jakarta.enterprise.context.ApplicationScoped;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Asks the IAM WAR whether a session cookie is valid (contract v1,
 * {@link SecurityContract#INTROSPECTION_PATH}). Two JVMs: {@code SMARTCARE_IAM_URL} points at
 * IAM's internal listener ({@code http://wildfly-iam:8081/iam/api/}). One JVM: the default is
 * WildFly's own HTTP listener on loopback.
 *
 * <p>Fails closed: a missing token, a timeout ({@value #TIMEOUT_MILLIS} ms), a refused connection
 * or any non-200 answer yields UNAVAILABLE (503), never a default allow and never a cached one
 * (an IAM failure empties the optional {@link IntrospectionCache}, which is off by default).
 * The service token is read from {@link ServiceTokenSource} on every call, so a rotated token
 * file is picked up without a restart.
 */
@ApplicationScoped
public class IamIntrospectionClient implements IdentityVerifier {

    private static final Logger LOG = Logger.getLogger(IamIntrospectionClient.class.getName());
    static final int MAX_SESSION_ID_CHARS = 512;
    static final long TIMEOUT_MILLIS = 1_000;

    private final URI endpoint;
    private final ServiceTokenSource tokens;
    private final HttpClient http;
    private final Duration timeout;
    private final IntrospectionCache cache;
    private final AtomicBoolean warnedMissingToken = new AtomicBoolean();

    public IamIntrospectionClient() {
        this(defaultIamBase(), ServiceTokenSource.fromEnvironment(false), Duration.ofMillis(TIMEOUT_MILLIS),
                IntrospectionCache.fromEnvironment());
    }

    IamIntrospectionClient(URI iamBase, ServiceTokenSource tokens, Duration timeout) {
        this(iamBase, tokens, timeout, IntrospectionCache.disabled());
    }

    IamIntrospectionClient(URI iamBase, ServiceTokenSource tokens, Duration timeout, IntrospectionCache cache) {
        String base = iamBase.toString().endsWith("/") ? iamBase.toString() : iamBase + "/";
        this.endpoint = URI.create(base).resolve(SecurityContract.INTROSPECTION_PATH);
        this.tokens = tokens;
        this.timeout = timeout;
        this.cache = cache;
        this.http = HttpClient.newBuilder()
                .proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(timeout)
                .build();
    }

    @Override
    public Verification verify(String sessionId) {
        if (sessionId == null || sessionId.isBlank() || sessionId.length() > MAX_SESSION_ID_CHARS) {
            return Verification.unauthenticated();
        }
        Optional<Verification> cached = cache.get(sessionId).map(Verification::authenticated);
        if (cached.isPresent()) {
            return cached.get();
        }
        ServiceToken token = tokens.current();
        if (!token.isConfigured()) {
            if (warnedMissingToken.compareAndSet(false, true)) {
                LOG.severe("The service token (" + SecurityContract.SERVICE_TOKEN_FILE_ENV + " or "
                        + SecurityContract.SERVICE_TOKEN_ENV + ") is missing or shorter than "
                        + ServiceToken.MIN_LENGTH + " characters; protected API routes return 503.");
            }
            return unavailable();
        }
        warnedMissingToken.set(false);
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header(SecurityContract.SERVICE_TOKEN_HEADER, token.value().orElseThrow())
                .POST(HttpRequest.BodyPublishers.ofString(IdentityJson.request(sessionId), StandardCharsets.UTF_8));
        // IAM keeps the API's request ID, so one browser request has one ID in both WARs' logs.
        RequestContext.current().ifPresent(current ->
                builder.header(RequestContext.REQUEST_ID_HEADER, current.requestId()));
        HttpRequest request = builder.build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                LOG.warning("IAM introspection returned HTTP " + response.statusCode());
                return unavailable();
            }
            return IdentityJson.parse(response.body())
                    .map(identity -> {
                        cache.put(sessionId, identity);
                        return Verification.authenticated(identity);
                    })
                    .orElseGet(() -> {
                        cache.invalidate(sessionId);
                        return Verification.unauthenticated();
                    });
        } catch (IOException e) {
            LOG.warning("IAM introspection failed: " + e.getClass().getSimpleName());
            return unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unavailable();
        }
    }

    /** Never answers from the cache once IAM is known to be failing. */
    private Verification unavailable() {
        cache.clear();
        return Verification.unavailable();
    }

    URI endpoint() {
        return endpoint;
    }

    static URI defaultIamBase() {
        String configured = System.getenv(SecurityContract.IAM_URL_ENV);
        if (configured != null && !configured.isBlank()) return URI.create(configured.trim());
        int port = Integer.getInteger("jboss.http.port", 8080)
                + Integer.getInteger("jboss.socket.binding.port-offset", 0);
        return URI.create("http://127.0.0.1:" + port + "/iam/api/");
    }
}
