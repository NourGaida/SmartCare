package com.smartcare.core.security;

import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;

import java.io.StringReader;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/** JSON form of the introspection response exchanged between IAM and API. */
public final class IdentityJson {

    private IdentityJson() {
    }

    public static String active(AuthenticatedIdentity identity) {
        return Json.createObjectBuilder()
                .add("active", true)
                .add("userId", identity.userId())
                .add("role", identity.role())
                .add("csrfToken", identity.csrfToken())
                .add("expiresAt", identity.expiresAt().toString())
                .build().toString();
    }

    public static String inactive() {
        return Json.createObjectBuilder().add("active", false).build().toString();
    }

    /** Returns the identity only for a well-formed {@code active:true} document. */
    public static Optional<AuthenticatedIdentity> parse(String body) {
        if (body == null || body.isBlank() || body.length() > 4096) return Optional.empty();
        try (JsonReader reader = Json.createReader(new StringReader(body))) {
            JsonValue value = reader.readValue();
            if (value.getValueType() != JsonValue.ValueType.OBJECT) return Optional.empty();
            JsonObject json = value.asJsonObject();
            if (!json.getBoolean("active", false)) return Optional.empty();
            return Optional.of(new AuthenticatedIdentity(
                    json.getString("userId", null),
                    json.getString("role", null),
                    json.getString("csrfToken", null),
                    Instant.parse(json.getString("expiresAt", ""))));
        } catch (JsonException | ClassCastException | IllegalArgumentException
                 | DateTimeParseException | NullPointerException invalid) {
            return Optional.empty();
        }
    }
}
