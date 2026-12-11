package com.smartcare.api.security;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.SecurityContract;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Optional short-lived cache of positive introspection answers (decision D10, ADR-0017).
 *
 * <p><strong>Off by default</strong> ({@code SMARTCARE_INTROSPECTION_CACHE_TTL_SECONDS=0}): the
 * scope requires a logout or an expired session to take effect at once, so every request is
 * checked with IAM. With a TTL above 0, a revoked session can still be served for up to that many
 * seconds; enabling it in production is a documented deviation that needs approval.
 *
 * <p>When enabled: only active sessions are stored, never a refusal or an IAM failure; an entry
 * lives for the TTL but never past the session's own {@code expiresAt}; an inactive answer from
 * IAM removes the entry; any IAM failure empties the cache, so an outage noticed on one request
 * is never answered from the cache on the next; at most {@value #MAX_ENTRIES} entries, beyond
 * which new sessions are simply not cached. Keys are SHA-256 hashes of the session ID.
 */
final class IntrospectionCache {

    static final int MAX_ENTRIES = 10_000;
    static final Duration MAX_TTL = Duration.ofSeconds(300);
    private static final Logger LOG = Logger.getLogger(IntrospectionCache.class.getName());

    private record Entry(AuthenticatedIdentity identity, Instant until) {
    }

    private final Duration ttl;
    private final Clock clock;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    IntrospectionCache(Duration ttl, Clock clock) {
        this.ttl = ttl == null || ttl.isNegative() ? Duration.ZERO : ttl;
        this.clock = clock;
    }

    static IntrospectionCache disabled() {
        return new IntrospectionCache(Duration.ZERO, Clock.systemUTC());
    }

    static IntrospectionCache fromEnvironment() {
        IntrospectionCache cache = new IntrospectionCache(
                ttl(System.getenv(SecurityContract.INTROSPECTION_CACHE_TTL_ENV)), Clock.systemUTC());
        if (cache.enabled()) {
            LOG.warning("Introspection cache ENABLED, TTL " + cache.ttl.toSeconds() + " s: a logged-out session can be"
                    + " accepted for up to " + cache.ttl.toSeconds() + " s. This deviates from the scope (ADR-0017)"
                    + " and must not be used in production without approval.");
        } else {
            LOG.info("Introspection cache disabled (TTL 0 s): every request is checked with IAM.");
        }
        return cache;
    }

    /** Whole seconds, 0 to {@link #MAX_TTL}; anything else is logged and means 0 (off) or the cap. */
    static Duration ttl(String raw) {
        if (raw == null || raw.isBlank()) {
            return Duration.ZERO;
        }
        long seconds;
        try {
            seconds = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            LOG.severe(SecurityContract.INTROSPECTION_CACHE_TTL_ENV + " is not a whole number of seconds; the cache stays off.");
            return Duration.ZERO;
        }
        if (seconds < 0) {
            LOG.severe(SecurityContract.INTROSPECTION_CACHE_TTL_ENV + " is negative; the cache stays off.");
            return Duration.ZERO;
        }
        if (seconds > MAX_TTL.toSeconds()) {
            LOG.warning(SecurityContract.INTROSPECTION_CACHE_TTL_ENV + " is above " + MAX_TTL.toSeconds() + "; using " + MAX_TTL.toSeconds() + ".");
            return MAX_TTL;
        }
        return Duration.ofSeconds(seconds);
    }

    boolean enabled() {
        return !ttl.isZero();
    }

    Duration ttl() {
        return ttl;
    }

    Optional<AuthenticatedIdentity> get(String sessionId) {
        if (!enabled()) {
            return Optional.empty();
        }
        String key = key(sessionId);
        Entry entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (!clock.instant().isBefore(entry.until())) {
            entries.remove(key, entry);
            return Optional.empty();
        }
        return Optional.of(entry.identity());
    }

    /** Stores an active session; does nothing when the cache is off or the session already ended. */
    void put(String sessionId, AuthenticatedIdentity identity) {
        if (!enabled() || identity == null || identity.expiresAt() == null) {
            return;
        }
        Instant now = clock.instant();
        Instant until = now.plus(ttl);
        if (identity.expiresAt().isBefore(until)) {
            until = identity.expiresAt();
        }
        if (!until.isAfter(now)) {
            return;
        }
        if (entries.size() >= MAX_ENTRIES) {
            entries.values().removeIf(entry -> !now.isBefore(entry.until()));
            if (entries.size() >= MAX_ENTRIES) {
                return;
            }
        }
        entries.put(key(sessionId), new Entry(identity, until));
    }

    void invalidate(String sessionId) {
        if (enabled()) {
            entries.remove(key(sessionId));
        }
    }

    void clear() {
        entries.clear();
    }

    int size() {
        return entries.size();
    }

    boolean holdsRawKey(String sessionId) {
        return entries.containsKey(sessionId);
    }

    private static String key(String sessionId) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(sessionId.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }
}
