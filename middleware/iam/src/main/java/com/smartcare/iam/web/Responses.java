package com.smartcare.iam.web;

import jakarta.json.Json;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

final class Responses {
    private Responses() {
    }

    static Response json(int status, String body) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).entity(body)
                .header("Cache-Control", "no-store").build();
    }

    static Response error(int status, String code, String message) {
        return json(status, Json.createObjectBuilder().add("error", code).add("message", message).build().toString());
    }
}
