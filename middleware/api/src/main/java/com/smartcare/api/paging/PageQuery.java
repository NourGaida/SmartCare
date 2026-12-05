package com.smartcare.api.paging;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * Query parameters shared by every bounded list route: {@code from} and {@code to} (ISO-8601,
 * converted to UTC), {@code limit} and an opaque {@code cursor}. The window is half-open,
 * {@code from <= t < to}. Results are always newest first.
 */
public record PageQuery(Instant from, Instant to, int limit, Cursor cursor) {

    public static final int DEFAULT_LIMIT = 500;
    public static final int MAX_LIMIT = 2000;
    public static final Duration DEFAULT_WINDOW = Duration.ofHours(24);
    public static final Duration MAX_WINDOW = Duration.ofDays(7);

    /** Measurements, predictions and exports: a missing window means the last 24 hours. */
    public static PageQuery windowed(String from, String to, String limit, String cursor, Clock clock) {
        Instant end = blank(to) ? clock.instant() : instant(to);
        Instant start = blank(from) ? end.minus(DEFAULT_WINDOW) : instant(from);
        return new PageQuery(checkWindow(start, end), end, limit(limit), Cursor.decode(cursor));
    }

    /**
     * Alerts: no window unless {@code from} or {@code to} is given; then the missing bound
     * defaults as in {@link #windowed} and the same 7-day maximum applies.
     */
    public static PageQuery optionalWindow(String from, String to, String limit, String cursor, Clock clock) {
        if (blank(from) && blank(to)) {
            return new PageQuery(null, null, limit(limit), Cursor.decode(cursor));
        }
        return windowed(from, to, limit, cursor, clock);
    }

    public boolean hasWindow() {
        return from != null;
    }

    private static Instant checkWindow(Instant start, Instant end) {
        if (!start.isBefore(end)) {
            throw new InvalidQueryException("invalid_window", "from must be earlier than to.");
        }
        if (Duration.between(start, end).compareTo(MAX_WINDOW) > 0) {
            throw new InvalidQueryException("window_too_large", "The time window cannot exceed 7 days.");
        }
        return start;
    }

    private static Instant instant(String value) {
        try {
            return Instant.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw new InvalidQueryException("invalid_window",
                    "from and to must be ISO-8601 instants, for example 2026-12-05T10:00:00Z.");
        }
    }

    private static int limit(String value) {
        if (blank(value)) {
            return DEFAULT_LIMIT;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            parsed = value.strip().matches("\\d{1,30}") ? MAX_LIMIT : 0;
        }
        if (parsed < 1) {
            throw new InvalidQueryException("invalid_limit", "limit must be a positive whole number.");
        }
        return Math.min(parsed, MAX_LIMIT);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
