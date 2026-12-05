package com.smartcare.api.paging;

import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.gt;
import static com.mongodb.client.model.Filters.gte;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Filters.lte;
import static com.mongodb.client.model.Filters.or;

/**
 * Position after the last row of a page: its sort time and its {@code _id}, the tie-breaker
 * that makes the order total. Clients receive it as an opaque base64url string.
 */
public record Cursor(Instant at, Object id) {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final int MAX_LENGTH = 256;

    public static Cursor after(Document row, String timeField) {
        return new Cursor(row.getDate(timeField).toInstant(), row.get("_id"));
    }

    public String encode() {
        String type = id instanceof ObjectId ? "o" : "s";
        String value = id instanceof ObjectId objectId ? objectId.toHexString() : String.valueOf(id);
        return ENCODER.encodeToString((at.toEpochMilli() + ":" + type + ":" + value).getBytes(StandardCharsets.UTF_8));
    }

    /** {@code null} for a missing cursor; {@link InvalidQueryException} for one this API did not issue. */
    public static Cursor decode(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        try {
            if (encoded.length() > MAX_LENGTH) {
                throw new IllegalArgumentException("too long");
            }
            String[] parts = new String(DECODER.decode(encoded.strip()), StandardCharsets.UTF_8).split(":", 3);
            Instant at = Instant.ofEpochMilli(Long.parseLong(parts[0]));
            Object id = switch (parts[1]) {
                case "o" -> new ObjectId(parts[2]);
                case "s" -> {
                    if (parts[2].isEmpty()) throw new IllegalArgumentException("empty id");
                    yield parts[2];
                }
                default -> throw new IllegalArgumentException("unknown id type");
            };
            return new Cursor(at, id);
        } catch (RuntimeException e) {
            throw new InvalidQueryException("invalid_cursor", "The cursor is invalid. Request the first page again.");
        }
    }

    /** Rows strictly after this position in newest-first order. */
    public Bson olderThan(String timeField) {
        Date time = Date.from(at);
        return and(lte(timeField, time), or(lt(timeField, time), and(eq(timeField, time), lt("_id", id))));
    }

    /** Rows strictly after this position in oldest-first order (exports). */
    public Bson newerThan(String timeField) {
        Date time = Date.from(at);
        return and(gte(timeField, time), or(gt(timeField, time), and(eq(timeField, time), gt("_id", id))));
    }
}
