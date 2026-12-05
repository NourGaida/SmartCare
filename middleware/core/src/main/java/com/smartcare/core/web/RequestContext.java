package com.smartcare.core.web;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The request ID and client of the HTTP request the current thread serves (TASK 04 Phase D).
 * Each WAR's {@code RequestIdFilter} opens a scope for every {@code /api/*} request. While it is
 * open, the thread name ends with {@code rid=<request ID>}, so WildFly's log pattern, which
 * prints the thread name ({@code %t}), puts the ID on every log line of that request.
 */
public final class RequestContext {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String CLIENT_HEADER = "X-SmartCare-Client";
    public static final String DEFAULT_CLIENT = "web";
    public static final String UNKNOWN_CLIENT = "unknown";

    private static final Pattern UUID_FORM = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern HEX_32 = Pattern.compile("[0-9a-fA-F]{32}");
    private static final Pattern CLIENT = Pattern.compile("[a-z0-9][a-z0-9._-]{0,31}");
    private static final ThreadLocal<Current> CURRENT = new ThreadLocal<>();

    /** The request this thread serves. */
    public record Current(String requestId, String client) {
    }

    /** Ends the request: forgets it and gives the thread its own name back. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    private RequestContext() {
    }

    /**
     * Starts serving a request. A valid incoming {@code X-Request-Id} is kept (lower-cased);
     * anything else is replaced by a new random UUID.
     */
    public static Scope open(String requestIdHeader, String clientHeader) {
        Current current = new Current(requestId(requestIdHeader), client(clientHeader));
        Current previous = CURRENT.get();
        Thread thread = Thread.currentThread();
        String name = thread.getName();
        CURRENT.set(current);
        thread.setName(name + " rid=" + current.requestId());
        return () -> {
            thread.setName(name);
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        };
    }

    public static Optional<Current> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static boolean isValidRequestId(String candidate) {
        return candidate != null && (UUID_FORM.matcher(candidate).matches() || HEX_32.matcher(candidate).matches());
    }

    static String requestId(String candidate) {
        String value = candidate == null ? "" : candidate.strip();
        return isValidRequestId(value) ? value.toLowerCase(Locale.ROOT) : UUID.randomUUID().toString();
    }

    /** {@code web} when absent; a short lower-case name when valid; otherwise {@code unknown}. */
    static String client(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return DEFAULT_CLIENT;
        }
        String value = candidate.strip().toLowerCase(Locale.ROOT);
        return CLIENT.matcher(value).matches() ? value : UNKNOWN_CLIENT;
    }
}
