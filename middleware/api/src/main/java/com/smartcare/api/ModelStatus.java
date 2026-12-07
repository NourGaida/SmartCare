package com.smartcare.api;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.Json;
import jakarta.json.JsonObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.time.Duration;

@ApplicationScoped
public class ModelStatus {
    private static final int TIMEOUT_MS = 600;
    private static final long CACHE_NANOS = Duration.ofSeconds(10).toNanos();
    private static final JsonObject UNAVAILABLE = Json.createObjectBuilder()
            .add("available", false).add("experimental", true).build();

    private final String endpoint;
    private JsonObject cached;
    private long checked;

    public ModelStatus() {
        this(System.getenv("SMARTCARE_ML_STATUS_URL"));
    }

    ModelStatus(String endpoint) {
        this.endpoint = endpoint;
    }

    public synchronized JsonObject status() {
        if (cached == null || System.nanoTime() - checked >= CACHE_NANOS) {
            cached = read();
            checked = System.nanoTime();
        }
        return cached;
    }

    private JsonObject read() {
        if (endpoint == null || endpoint.isBlank()) return UNAVAILABLE;
        HttpURLConnection connection = null;
        try {
            URI uri = URI.create(endpoint);
            if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) return UNAVAILABLE;
            connection = (HttpURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            if (connection.getResponseCode() != 200) return UNAVAILABLE;
            byte[] body;
            try (var stream = connection.getInputStream()) {
                body = stream.readNBytes(4097);
            }
            if (body.length > 4096) return UNAVAILABLE;
            try (var reader = Json.createReader(new ByteArrayInputStream(body))) {
                JsonObject info = reader.readObject();
                String version = info.getString("modelVersion", "");
                if (!version.matches("[a-z0-9_-]{1,96}") || !"shadow".equals(info.getString("mode", ""))) {
                    return UNAVAILABLE;
                }
                return Json.createObjectBuilder().add("available", true).add("experimental", true)
                        .add("modelVersion", version).build();
            }
        } catch (IOException | RuntimeException e) {
            return UNAVAILABLE;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
