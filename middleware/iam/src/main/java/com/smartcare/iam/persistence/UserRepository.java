package com.smartcare.iam.persistence;

import com.smartcare.core.persistence.CollectionNames;
import com.smartcare.core.persistence.MongoProvider;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Updates;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;

import java.util.Optional;
import java.util.Locale;

@ApplicationScoped
public class UserRepository {

    public static final String COLLECTION = CollectionNames.USERS;
    private final MongoCollection<Document> collection;

    protected UserRepository() { this.collection = null; }

    @Inject
    public UserRepository(MongoProvider provider) { this(provider.database()); }

    public UserRepository(MongoDatabase database) {
        this.collection = database.getCollection(COLLECTION);
        collection.createIndex(Indexes.ascending("email"), new IndexOptions().unique(true).name("uq_user_email"));
        collection.createIndex(Indexes.ascending("userId"), new IndexOptions().unique(true).name("uq_user_id"));
    }

    public Optional<Document> findByEmail(String email) {
        if (email == null) return Optional.empty();
        return Optional.ofNullable(collection.find(Filters.eq("email", email.toLowerCase(Locale.ROOT))).first());
    }

    public Optional<Document> findByUserId(String userId) {
        if (userId == null) return Optional.empty();
        return Optional.ofNullable(collection.find(Filters.eq("userId", userId)).first());
    }

    public void insert(Document user) { collection.insertOne(user); }

    /**
     * Replaces a password hash only while it is still {@code current}, so an upgrade never
     * overwrites a password changed in the meantime. Returns whether it was replaced.
     */
    public boolean replacePasswordHash(String userId, String current, String replacement) {
        return collection.updateOne(Filters.and(Filters.eq("userId", userId), Filters.eq("passwordHash", current)),
                Updates.set("passwordHash", replacement)).getModifiedCount() == 1;
    }
}
