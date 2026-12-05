package com.smartcare.api.security;

import com.smartcare.core.security.IdentityJson;
import com.smartcare.core.security.SecurityContract;
import com.smartcare.core.security.ServiceToken;
import com.smartcare.core.web.RequestContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Asks the IAM WAR whether a session cookie is valid. The call stays on the server: by
 * default it targets WildFly's own HTTP listener on the loopback interface
 * ({@code http://127.0.0.1:<jboss.http.port + port-offset>/iam/api/}). Override it with
 * {@code SMARTCARE_IAM_URL}. Fails closed: any transport problem yields UNAVAILABLE.
 */
@ApplicationScoped
public class IamIntrospectionClient implements IdentityVerifier {

    private static final Logger LOG = Logger.getLogger(IamIntrospectionClient.class.getName());
    static final int MAX_SESSION_ID_CHARS = 512;

    private final URI endpoint;
    private final ServiceToken token;
    private final HttpClient http;
    private final Duration timeout;
    private final AtomicBoolean warnedMissingToken = new AtomicBoolean();

    public IamIntrospectionClient() {
        this(defaultIamBase(), ServiceToken.fromEnvironment(), Duration.ofSeconds(3));
    }

    IamIntrospectionClient(URI iamBase, ServiceToken token, Duration timeout) {
        String base = iamBase.toString().endsWith("/") ? iamBase.toString() : iamBase + "/";
        this.endpoint = URI.create(base).resolve(SecurityContract.INTROSPECTION_PATH);
        this.token = token;
        this.timeout = timeout;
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
        if (!token.isConfigured()) {
            if (warnedMissingToken.compareAndSet(false, true)) {
                LOG.severe(SecurityContract.SERVICE_TOKEN_ENV + " is missing or shorter than "
                        + ServiceToken.MIN_LENGTH + " characters; protected API routes return 503.");
            }
            return Verification.unavailable();
        }
        String body = Json.createObjectBuilder().add("sessionId", sessionId).build().toString();
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header(SecurityContract.SERVICE_TOKEN_HEADER, token.value().orElseThrow())
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        // IAM keeps the API's request ID, so one browser request has one ID in both WARs' logs.
        RequestContext.current().ifPresent(current ->
                builder.header(RequestContext.REQUEST_ID_HEADER, current.requestId()));
        HttpRequest request = builder.build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                LOG.warning("IAM introspection returned HTTP " + response.statusCode());
                return Verification.unavailable();
            }
            return IdentityJson.parse(response.body())
                    .map(Verification::authenticated)
                    .orElseGet(Verification::unauthenticated);
        } catch (IOException e) {
            LOG.warning("IAM introspection failed: " + e.getClass().getSimpleName());
            return Verification.unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verification.unavailable();
        }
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
