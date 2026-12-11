package com.smartcare.core.persistence;

import org.bson.Document;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * MongoDB definitions owned by the deployment (deploy/mongo/*.json), packaged into core at build
 * time. The same files feed the mongosh scripts that create them with admin rights, so the Java
 * code and the server scripts can never disagree on a validator, an index or a view.
 */
public final class MongoDefinitions {

    /** Validator and indexes of {@code audit_events}. */
    public static final String AUDIT_EVENTS = "audit-events.json";
    /** The read-only {@code user_directory} view over {@code users}. */
    public static final String USER_DIRECTORY = "user-directory.json";

    /** Error codes the schema code reacts to. */
    public static final int UNAUTHORIZED = 13;
    public static final int NAMESPACE_EXISTS = 48;

    private MongoDefinitions() {
    }

    public static Document load(String name) {
        String resource = "/com/smartcare/core/mongo/" + name;
        try (InputStream in = MongoDefinitions.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing MongoDB definition " + resource);
            }
            return Document.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
