package com.smartcare.api.security;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

/** The introspection cache on its own, OFF and ON (decision D10). */
class IntrospectionCacheTest {

    private static final Instant NOW = Instant.parse("2026-12-06T12:00:00Z");
    private final MutableClock clock = new MutableClock(NOW);

    private static AuthenticatedIdentity until(Instant expiresAt) {
        return new AuthenticatedIdentity("u-1", Roles.PATIENT, "csrf", expiresAt);
    }

    @Test
    void ttlFromTheEnvironmentDefaultsToOffAndRejectsBadValues() {
        assertEquals(Duration.ZERO, IntrospectionCache.ttl(null));
        assertEquals(Duration.ZERO, IntrospectionCache.ttl(""));
        assertEquals(Duration.ZERO, IntrospectionCache.ttl("0"));
        assertEquals(Duration.ZERO, IntrospectionCache.ttl("-5"), "negative means off");
        assertEquals(Duration.ZERO, IntrospectionCache.ttl("15s"), "not a number means off");
        assertEquals(Duration.ofSeconds(15), IntrospectionCache.ttl(" 15 "));
        assertEquals(IntrospectionCache.MAX_TTL, IntrospectionCache.ttl("86400"));
        assertFalse(IntrospectionCache.disabled().enabled());
    }

    @Test
    void offStoresNothing() {
        IntrospectionCache cache = new IntrospectionCache(Duration.ZERO, clock);
        cache.put("s-1", until(NOW.plusSeconds(3600)));
        assertEquals(0, cache.size());
        assertTrue(cache.get("s-1").isEmpty());
        IntrospectionCache negative = new IntrospectionCache(Duration.ofSeconds(-1), clock);
        assertFalse(negative.enabled());
    }

    @Test
    void onServesUntilTheTtlAndNeverPastIt() {
        IntrospectionCache cache = new IntrospectionCache(Duration.ofSeconds(15), clock);
        cache.put("s-1", until(NOW.plusSeconds(3600)));
        assertTrue(cache.get("s-1").isPresent());
        clock.advance(Duration.ofSeconds(14));
        assertTrue(cache.get("s-1").isPresent());
        clock.advance(Duration.ofSeconds(1));
        assertTrue(cache.get("s-1").isEmpty(), "expired at exactly the TTL");
        assertEquals(0, cache.size(), "the stale entry is removed");
    }

    @Test
    void onNeverServesASessionPastItsOwnExpiry() {
        IntrospectionCache cache = new IntrospectionCache(Duration.ofSeconds(60), clock);
        cache.put("s-1", until(NOW.plusSeconds(5)));
        clock.advance(Duration.ofSeconds(5));
        assertTrue(cache.get("s-1").isEmpty());
        cache.put("s-2", until(NOW.plusSeconds(5)));
        cache.put("s-3", until(NOW.minusSeconds(1)));
        assertEquals(0, cache.size(), "a session that has already ended is never stored");
    }

    @Test
    void invalidateAndClearRemoveEntries() {
        IntrospectionCache cache = new IntrospectionCache(Duration.ofSeconds(15), clock);
        cache.put("s-1", until(NOW.plusSeconds(3600)));
        cache.put("s-2", until(NOW.plusSeconds(3600)));
        cache.invalidate("s-1");
        assertTrue(cache.get("s-1").isEmpty());
        assertTrue(cache.get("s-2").isPresent());
        cache.clear();
        assertEquals(0, cache.size());
    }

    @Test
    void atMostTenThousandEntriesAndExpiredOnesMakeRoom() {
        IntrospectionCache cache = new IntrospectionCache(Duration.ofSeconds(15), clock);
        for (int i = 0; i < IntrospectionCache.MAX_ENTRIES; i++) {
            cache.put("s-" + i, until(NOW.plusSeconds(3600)));
        }
        cache.put("one-too-many", until(NOW.plusSeconds(3600)));
        assertEquals(IntrospectionCache.MAX_ENTRIES, cache.size());
        assertTrue(cache.get("one-too-many").isEmpty(), "a full cache skips new sessions; they are checked with IAM");
        clock.advance(Duration.ofSeconds(15));
        cache.put("after-expiry", until(NOW.plusSeconds(3600)));
        assertEquals(1, cache.size(), "expired entries were evicted");
        assertTrue(cache.get("after-expiry").isPresent());
    }

    @Test
    void sessionIdsAreStoredHashed() {
        IntrospectionCache cache = new IntrospectionCache(Duration.ofSeconds(15), clock);
        cache.put("raw-session-id", until(NOW.plusSeconds(3600)));
        assertTrue(cache.get("raw-session-id").isPresent());
        assertFalse(cache.holdsRawKey("raw-session-id"));
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) { this.now = now; }

        void advance(Duration duration) { now = now.plus(duration); }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
