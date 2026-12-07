package com.smartcare.api;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelStatusTest {
    @Test
    void missingConfigurationKeepsAStableUnavailableResponse() {
        var status = new ModelStatus(null).status();
        assertFalse(status.getBoolean("available"));
        assertTrue(status.getBoolean("experimental"));
    }

    @Test
    void proxiesOnlyPublicModelMetadataFromPrivateInference() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/model-info", exchange -> {
            byte[] response = "{\"mode\":\"shadow\",\"modelVersion\":\"candidate-1\",\"threshold\":0.4}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            try (var body = exchange.getResponseBody()) { body.write(response); }
        });
        server.start();
        try {
            var probe = new ModelStatus("http://127.0.0.1:" + server.getAddress().getPort() + "/model-info");
            var status = probe.status();
            assertTrue(status.getBoolean("available"));
            assertEquals("candidate-1", status.getString("modelVersion"));
            assertFalse(status.containsKey("threshold"));
        } finally {
            server.stop(0);
        }
    }
}
