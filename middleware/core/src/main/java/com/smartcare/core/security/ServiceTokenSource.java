package com.smartcare.core.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;

/**
 * Where the API-to-IAM service token comes from, so it can be rotated without a restart
 * (ADR-0017, deploy/scripts/rotate-service-token.sh).
 *
 * <ul>
 *   <li>{@code SMARTCARE_SERVICE_TOKEN_FILE} (preferred): the file is read again at most every
 *       {@link #RELOAD_INTERVAL}. A missing, unreadable or too-short file keeps the last valid
 *       token and logs an error, so a broken write never locks the API out.</li>
 *   <li>{@code SMARTCARE_SERVICE_TOKEN}: a fixed value, the one-JVM stack's form.</li>
 *   <li>IAM also accepts a previous token ({@code SMARTCARE_SERVICE_TOKEN_PREVIOUS_FILE} or
 *       {@code SMARTCARE_SERVICE_TOKEN_PREVIOUS}) during a rotation. For it, an empty or absent
 *       file means "no previous token": that is how a rotation ends.</li>
 * </ul>
 * Token values are never logged; messages name the file only.
 */
public final class ServiceTokenSource {

    public static final Duration RELOAD_INTERVAL = Duration.ofSeconds(5);
    private static final Logger LOG = Logger.getLogger(ServiceTokenSource.class.getName());

    private final Slot current;
    private final Slot previous;

    private ServiceTokenSource(Slot current, Slot previous) {
        this.current = current;
        this.previous = previous;
    }

    /** API: the current token only. IAM: the current token and, during a rotation, the previous one. */
    public static ServiceTokenSource fromEnvironment(boolean acceptPrevious) {
        return create(System::getenv, acceptPrevious, Clock.systemUTC(), RELOAD_INTERVAL);
    }

    /** Fixed values, as from environment variables; {@code previous} may be null. */
    public static ServiceTokenSource fixed(String current, String previous) {
        return new ServiceTokenSource(Slot.fixed(current), Slot.fixed(previous));
    }

    static ServiceTokenSource create(UnaryOperator<String> env, boolean acceptPrevious, Clock clock, Duration interval) {
        Slot current = slot(env.apply(SecurityContract.SERVICE_TOKEN_FILE_ENV),
                System.getProperty(ServiceToken.PROPERTY, env.apply(SecurityContract.SERVICE_TOKEN_ENV)),
                "service token", true, clock, interval);
        Slot previous = acceptPrevious
                ? slot(env.apply(SecurityContract.SERVICE_TOKEN_PREVIOUS_FILE_ENV),
                       env.apply(SecurityContract.SERVICE_TOKEN_PREVIOUS_ENV),
                       "previous service token", false, clock, interval)
                : Slot.fixed(null);
        return new ServiceTokenSource(current, previous);
    }

    private static Slot slot(String file, String value, String name, boolean keepLastGood, Clock clock, Duration interval) {
        if (file != null && !file.isBlank()) {
            return Slot.file(Path.of(file.trim()), name, keepLastGood, clock, interval);
        }
        return Slot.fixed(value);
    }

    /** The token the API sends. Not configured means introspection stays closed. */
    public ServiceToken current() {
        return current.get();
    }

    public boolean isConfigured() {
        return current.get().isConfigured();
    }

    /** IAM: true when {@code provided} equals the current or, during a rotation, the previous token. */
    public boolean matches(String provided) {
        // Both comparisons always run (constant time each, no early exit between them).
        boolean currentMatches = current.get().matches(provided);
        boolean previousMatches = previous.get().matches(provided);
        return currentMatches | previousMatches;
    }

    private static final class Slot {
        private final Path file;
        private final String name;
        private final boolean keepLastGood;
        private final Clock clock;
        private final Duration interval;
        private ServiceToken token;
        private Instant checkedAt;
        private boolean failing;

        private Slot(Path file, String name, boolean keepLastGood, Clock clock, Duration interval, ServiceToken token) {
            this.file = file;
            this.name = name;
            this.keepLastGood = keepLastGood;
            this.clock = clock;
            this.interval = interval;
            this.token = token;
        }

        static Slot fixed(String value) {
            return new Slot(null, null, false, null, null, ServiceToken.of(value));
        }

        static Slot file(Path file, String name, boolean keepLastGood, Clock clock, Duration interval) {
            return new Slot(file, name, keepLastGood, clock, interval, ServiceToken.of(null));
        }

        synchronized ServiceToken get() {
            if (file != null) {
                Instant now = clock.instant();
                if (checkedAt == null || !now.isBefore(checkedAt.plus(interval))) {
                    checkedAt = now;
                    reload();
                }
            }
            return token;
        }

        private void reload() {
            String raw;
            boolean unreadable = false;
            try {
                raw = Files.readString(file, StandardCharsets.UTF_8);
            } catch (NoSuchFileException missing) {
                raw = null;
            } catch (IOException | SecurityException e) {
                raw = null;
                unreadable = true;
            }
            ServiceToken read = ServiceToken.of(raw);
            if (read.isConfigured()) {
                if (failing) {
                    LOG.info("The " + name + " file " + file + " is valid again.");
                }
                failing = false;
                token = read;
                return;
            }
            if (keepLastGood) {
                if (!failing) {
                    LOG.severe("The " + name + " file " + file + " is "
                            + (unreadable ? "unreadable" : raw == null ? "missing" : "shorter than " + ServiceToken.MIN_LENGTH + " characters")
                            + (token.isConfigured() ? "; keeping the last valid token." : "; introspection stays closed."));
                }
                failing = true;
                return;
            }
            // Previous token: an absent or empty file is the normal state outside a rotation.
            boolean empty = raw == null || raw.isBlank();
            if (!empty || unreadable) {
                if (!failing) {
                    LOG.severe("The " + name + " file " + file + " is "
                            + (unreadable ? "unreadable" : "shorter than " + ServiceToken.MIN_LENGTH + " characters")
                            + "; no previous token is accepted.");
                }
                failing = true;
            } else {
                failing = false;
            }
            token = ServiceToken.of(null);
        }
    }
}
