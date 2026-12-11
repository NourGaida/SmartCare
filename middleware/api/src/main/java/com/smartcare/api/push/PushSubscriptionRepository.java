package com.smartcare.api.push;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.ReplaceOptions;
import com.smartcare.api.persistence.SchemaInitializer;
import com.smartcare.core.persistence.MongoProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import static com.mongodb.client.model.Filters.*;

/** API-owned storage. The single API JVM serializes cap checks, reassignment and mutations. */
@ApplicationScoped
public class PushSubscriptionRepository {
    public static final String COLLECTION = "push_subscriptions";
    public static final int PER_USER_LIMIT = 10;
    private final MongoCollection<Document> collection;
    private final SchemaInitializer schema;

    protected PushSubscriptionRepository() { collection = null; schema = null; }
    @Inject public PushSubscriptionRepository(MongoProvider provider, SchemaInitializer schema) {
        collection = provider.database().getCollection(COLLECTION);
        this.schema = schema;
    }

    // These boundaries also allow deterministic storage tests without a running database.
    protected void ready() { schema.ensureReady(); }
    protected Document byEndpoint(String endpoint) { return collection.find(eq("endpoint", endpoint)).first(); }
    protected long countOthers(String userId, String id) {
        return collection.countDocuments(and(eq("userId", userId), ne("_id", id)));
    }
    protected void save(Document row) {
        collection.replaceOne(eq("_id", row.getString("_id")), row, new ReplaceOptions().upsert(true));
    }

    /** Audit is invoked under the same lock, after validation/cap checks but before any write. */
    public synchronized Metadata subscribe(String userId, String endpoint, String p256dh, String auth,
                                            String userAgent, Consumer<String> audit) {
        ready();
        Document previous = byEndpoint(endpoint);
        String id = previous == null ? UUID.randomUUID().toString() : previous.getString("_id");
        if (countOthers(userId, id) >= PER_USER_LIMIT) throw new LimitException();
        boolean sameOwner = previous != null && userId.equals(previous.getString("userId"));
        Date created = sameOwner ? previous.getDate("createdAt") : Date.from(Instant.now());
        Document row = new Document("_id", id).append("userId", userId).append("endpoint", endpoint)
                .append("p256dh", p256dh).append("auth", auth).append("createdAt", created)
                .append("lastSuccessAt", sameOwner ? previous.getDate("lastSuccessAt") : null)
                .append("userAgent", shortAgent(userAgent));
        audit.accept(id);
        save(row);
        return metadata(row);
    }

    public List<Metadata> list(String userId) {
        ready();
        return collection.find(eq("userId", userId)).projection(new Document("_id", 1).append("createdAt", 1)
                        .append("lastSuccessAt", 1).append("userAgent", 1)).limit(PER_USER_LIMIT)
                .map(PushSubscriptionRepository::metadata).into(new ArrayList<>());
    }

    public Optional<Subscription> find(String id) {
        ready();
        return Optional.ofNullable(collection.find(eq("_id", id)).first()).map(PushSubscriptionRepository::subscription);
    }

    public List<Subscription> forUsers(Set<String> userIds) {
        if (userIds.isEmpty()) return List.of();
        ready();
        return collection.find(in("userId", userIds)).map(PushSubscriptionRepository::subscription).into(new ArrayList<>());
    }

    public synchronized boolean unsubscribe(String userId, String id, Consumer<String> audit) {
        var current = find(id).filter(row -> userId.equals(row.userId()));
        if (current.isEmpty()) return false;
        audit.accept(id);
        delete(current.get());
        return true;
    }

    public synchronized void succeeded(Subscription row) {
        ready();
        collection.updateOne(same(row), new Document("$set", new Document("lastSuccessAt", Date.from(Instant.now()))));
    }

    public synchronized boolean expired(Subscription row, Consumer<String> audit) {
        var current = find(row.id());
        if (current.isEmpty() || !current.get().equals(row)) return false;
        audit.accept(row.id());
        delete(row);
        return true;
    }

    protected void delete(Subscription row) { collection.deleteOne(same(row)); }
    private static org.bson.conversions.Bson same(Subscription row) {
        return and(eq("_id", row.id()), eq("userId", row.userId()), eq("endpoint", row.endpoint()),
                eq("p256dh", row.p256dh()), eq("auth", row.auth()));
    }

    static String shortAgent(String agent) {
        if (agent == null) return "";
        String printable = agent.replaceAll("[^\\x20-\\x7e]", "");
        return printable.substring(0, Math.min(160, printable.length()));
    }
    private static Metadata metadata(Document row) {
        Date success = row.getDate("lastSuccessAt");
        return new Metadata(row.getString("_id"), row.getDate("createdAt").toInstant(),
                success == null ? null : success.toInstant(), row.getString("userAgent"));
    }
    private static Subscription subscription(Document row) {
        return new Subscription(row.getString("_id"), row.getString("userId"), row.getString("endpoint"),
                row.getString("p256dh"), row.getString("auth"));
    }
    public record Metadata(String id, Instant createdAt, Instant lastSuccessAt, String userAgent) {}
    public record Subscription(String id, String userId, String endpoint, String p256dh, String auth) {
        @Override public String toString() { return "PushSubscription[id=" + id + "]"; }
    }
    public static class LimitException extends RuntimeException {}

}
