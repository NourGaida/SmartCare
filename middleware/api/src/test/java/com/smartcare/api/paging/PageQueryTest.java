package com.smartcare.api.paging;

import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PageQueryTest {

    private static final Instant NOW = Instant.parse("2026-12-05T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void missingWindowMeansTheLast24HoursAndDefaultLimit500() {
        PageQuery query = PageQuery.windowed(null, " ", null, null, CLOCK);
        assertEquals(NOW.minus(Duration.ofHours(24)), query.from());
        assertEquals(NOW, query.to());
        assertEquals(500, query.limit());
        assertNull(query.cursor());
        assertTrue(query.hasWindow());
    }

    @Test
    void explicitWindowIsKeptAndOneMissingBoundDefaults() {
        PageQuery both = PageQuery.windowed("2026-12-01T00:00:00Z", "2026-12-03T00:00:00Z", "10", null, CLOCK);
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), both.from());
        assertEquals(Instant.parse("2026-12-03T00:00:00Z"), both.to());
        PageQuery onlyTo = PageQuery.windowed(null, "2026-12-03T00:00:00Z", null, null, CLOCK);
        assertEquals(Instant.parse("2026-12-02T00:00:00Z"), onlyTo.from());
        PageQuery onlyFrom = PageQuery.windowed("2026-12-05T00:00:00Z", null, null, null, CLOCK);
        assertEquals(NOW, onlyFrom.to());
        PageQuery offset = PageQuery.windowed("2026-12-05T01:00:00+01:00", null, null, null, CLOCK);
        assertEquals(Instant.parse("2026-12-05T00:00:00Z"), offset.from());
    }

    @Test
    void windowOfExactly7DaysIsAcceptedAndLongerIsRefused() {
        assertEquals(Instant.parse("2026-11-28T12:00:00Z"),
                PageQuery.windowed("2026-11-28T12:00:00Z", null, null, null, CLOCK).from());
        assertCode("window_too_large", () -> PageQuery.windowed("2026-11-28T11:59:59Z", null, null, null, CLOCK));
        assertCode("window_too_large", () -> PageQuery.optionalWindow("2026-01-01T00:00:00Z", null, null, null, CLOCK));
    }

    @Test
    void emptyReversedOrMalformedWindowsAreRefused() {
        assertCode("invalid_window", () -> PageQuery.windowed(NOW.toString(), NOW.toString(), null, null, CLOCK));
        assertCode("invalid_window", () -> PageQuery.windowed("2026-12-05T13:00:00Z", null, null, null, CLOCK));
        assertCode("invalid_window", () -> PageQuery.windowed("yesterday", null, null, null, CLOCK));
        assertCode("invalid_window", () -> PageQuery.windowed(null, "2026-12-05", null, null, CLOCK));
    }

    @Test
    void limitIsCappedAt2000AndMustBePositive() {
        assertEquals(1, PageQuery.windowed(null, null, "1", null, CLOCK).limit());
        assertEquals(2000, PageQuery.windowed(null, null, "2000", null, CLOCK).limit());
        assertEquals(2000, PageQuery.windowed(null, null, "2001", null, CLOCK).limit());
        assertEquals(2000, PageQuery.windowed(null, null, "99999999999999999999", null, CLOCK).limit());
        for (String invalid : new String[] {"0", "-1", "ten", "1.5"}) {
            assertCode("invalid_limit", () -> PageQuery.windowed(null, null, invalid, null, CLOCK));
        }
    }

    @Test
    void alertsHaveNoWindowUnlessOneIsGiven() {
        PageQuery none = PageQuery.optionalWindow(null, null, null, null, CLOCK);
        assertFalse(none.hasWindow());
        assertNull(none.from());
        assertEquals(500, none.limit());
        PageQuery given = PageQuery.optionalWindow(null, "2026-12-04T00:00:00Z", null, null, CLOCK);
        assertEquals(Instant.parse("2026-12-03T00:00:00Z"), given.from());
    }

    @Test
    void cursorRoundTripsBothIdTypesAndRejectsForgedValues() {
        ObjectId objectId = new ObjectId();
        Cursor measurement = new Cursor(Instant.parse("2026-12-05T10:00:00.123Z"), objectId);
        assertEquals(measurement, Cursor.decode(measurement.encode()));
        Cursor alert = new Cursor(NOW, "4f1c2d7e-alert:with:colons");
        assertEquals(alert, Cursor.decode(alert.encode()));
        assertEquals(measurement, PageQuery.windowed(null, null, null, measurement.encode(), CLOCK).cursor());
        for (String forged : new String[] {"%%%", "bm90LWEtY3Vyc29y", "MTp4OnZhbHVl", "MTpvOm5vdC1oZXg", "MTpzOg",
                "x".repeat(300)}) {
            assertCode("invalid_cursor", () -> Cursor.decode(forged));
        }
        assertNull(Cursor.decode(null));
        assertNull(Cursor.decode(""));
    }

    private static void assertCode(String code, Runnable parse) {
        assertEquals(code, assertThrows(InvalidQueryException.class, parse::run).code());
    }
}
