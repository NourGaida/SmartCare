package com.smartcare.api.push;

import org.bson.Document;
import java.util.*;

/** Tests retain the real cap, reassignment and write-ahead implementation; only storage is replaced. */
public class MemorySubscriptions extends PushSubscriptionRepository {
    public final Map<String, Document> rows = new LinkedHashMap<>();
    public final Set<String> successful = new HashSet<>();
    @Override protected void ready() {}
    @Override protected Document byEndpoint(String endpoint) {
        return rows.values().stream().filter(row -> endpoint.equals(row.getString("endpoint"))).findFirst().orElse(null);
    }
    @Override protected long countOthers(String userId, String id) {
        return rows.values().stream().filter(row -> userId.equals(row.getString("userId")) && !id.equals(row.getString("_id"))).count();
    }
    @Override protected void save(Document row) { rows.put(row.getString("_id"), row); }
    @Override public List<Metadata> list(String userId) {
        return rows.values().stream().filter(row -> userId.equals(row.getString("userId")))
                .map(row -> new Metadata(row.getString("_id"), row.getDate("createdAt").toInstant(),
                        row.getDate("lastSuccessAt") == null ? null : row.getDate("lastSuccessAt").toInstant(), row.getString("userAgent"))).toList();
    }
    @Override public Optional<Subscription> find(String id) { return Optional.ofNullable(rows.get(id)).map(MemorySubscriptions::subscription); }
    @Override public List<Subscription> forUsers(Set<String> userIds) {
        return rows.values().stream().filter(row -> userIds.contains(row.getString("userId"))).map(MemorySubscriptions::subscription).toList();
    }
    @Override protected void delete(Subscription row) { rows.remove(row.id()); }
    @Override public void succeeded(Subscription row) { successful.add(row.id()); }
    private static Subscription subscription(Document row) {
        return new Subscription(row.getString("_id"), row.getString("userId"), row.getString("endpoint"), row.getString("p256dh"), row.getString("auth"));
    }
}
