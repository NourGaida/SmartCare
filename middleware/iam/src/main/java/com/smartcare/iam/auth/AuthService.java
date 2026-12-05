package com.smartcare.iam.auth;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.smartcare.iam.audit.AuditTrail;
import com.smartcare.iam.session.Session;
import com.smartcare.iam.session.SessionService;
import com.smartcare.iam.persistence.LoginAttemptRepository;
import com.smartcare.iam.persistence.UserRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.regex.Pattern;

@ApplicationScoped
public class AuthService {

    static final int MAX_ATTEMPTS = 5;
    static final long WINDOW_MINUTES = 15;
    static final String INVALID_CREDENTIALS = "invalid_credentials";
    private static final Logger LOG = Logger.getLogger(AuthService.class.getName());
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private final UserRepository users;
    private final LoginAttemptRepository attempts;
    private final PasswordHasher hasher;
    private final SessionService sessions;
    private final AuditTrail audit;
    private volatile String dummyHash;

    protected AuthService() { this.users=null; this.attempts=null; this.hasher=null; this.sessions=null; this.audit=null; }

    @Inject
    public AuthService(UserRepository users, LoginAttemptRepository attempts, PasswordHasher hasher,
                       SessionService sessions, AuditTrail audit) {
        this.users = users; this.attempts = attempts; this.hasher = hasher; this.sessions = sessions; this.audit = audit;
    }

    public Session login(String email, String password, String clientIp) {
        String normEmail = normalizeEmail(email);
        String ip = clientIp == null ? "unknown" : clientIp;
        try {
            checkRate("email:" + normEmail);
            checkRate("ip:" + ip);
        } catch (LoginException throttled) {
            audit.record(AuditTrail.account(AuditTrail.LOGIN_THROTTLED, null, null, accountId(normEmail), throttled.status()));
            throw throttled;
        }

        Document userDoc = users.findByEmail(normEmail).orElse(null);
        // Constant work: an unknown email costs one verification, like a known one.
        String hash = userDoc == null ? dummyHash() : userDoc.getString("passwordHash");
        boolean ok = hasher.verify(password == null ? "" : password, hash);
        boolean active = userDoc != null && Boolean.TRUE.equals(userDoc.getBoolean("active", false));
        if (userDoc == null || !ok || !active) {
            recordFailure("email:" + normEmail);
            recordFailure("ip:" + ip);
            // The account is named when the email matched one; the email itself is never stored.
            audit.record(AuditTrail.account(AuditTrail.LOGIN_FAILURE, null, null,
                    userDoc == null ? null : userDoc.getString("userId"), 401));
            throw new LoginException(401, INVALID_CREDENTIALS, "Invalid credentials");
        }
        String userId = userDoc.getString("userId");
        String role = userDoc.getString("role");
        // Write-ahead: no audit event, no session (503).
        audit.require(AuditTrail.account(AuditTrail.LOGIN_SUCCESS, userId, role, userId, 200));
        upgrade(userId, password, hash);
        attempts.reset("email:" + normEmail);
        attempts.reset("ip:" + ip);
        return sessions.create(userId, role);
    }

    public String registerPatient(String name, String email, String password) {
        String displayName = name == null ? "" : name.strip();
        String normalizedEmail = normalizeEmail(email);
        LoginException refused = validate(displayName, normalizedEmail, password);
        if (refused == null && users.findByEmail(normalizedEmail).isPresent()) {
            refused = emailInUse();
        }
        if (refused != null) {
            audit.record(AuditTrail.account(AuditTrail.SIGNUP, null, null, null, refused.status()));
            throw refused;
        }
        String userId = UUID.randomUUID().toString();
        // Write-ahead: no audit event, no account (503).
        audit.require(AuditTrail.account(AuditTrail.SIGNUP, null, null, userId, 201));
        try {
            users.insert(new Document("userId", userId)
                    .append("displayName", displayName)
                    .append("email", normalizedEmail)
                    .append("passwordHash", hasher.hash(password))
                    .append("role", "PATIENT")
                    .append("active", true)
                    .append("createdAt", Date.from(Instant.now())));
        } catch (MongoWriteException error) {
            if (error.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) {
                // Lost a race with another signup for the same email after the check above.
                audit.record(AuditTrail.account(AuditTrail.SIGNUP, null, null, userId, 409));
                throw emailInUse();
            }
            throw error;
        }
        return userId;
    }

    /**
     * The password is known only now: a hash made with an older iteration count is replaced by
     * one with the current count. A failed upgrade never fails the login; the next login retries.
     */
    private void upgrade(String userId, String password, String hash) {
        if (!hasher.needsRehash(hash)) {
            return;
        }
        try {
            users.replacePasswordHash(userId, hash, hasher.hash(password));
        } catch (RuntimeException e) {
            LOG.warning("Password hash upgrade failed (" + e.getClass().getSimpleName() + "); the next login retries.");
        }
    }

    /** Made once per deployment with the current count, so unknown emails cost one verification. */
    private String dummyHash() {
        String hash = dummyHash;
        if (hash == null) {
            hash = hasher.hash(UUID.randomUUID().toString());
            dummyHash = hash;
        }
        return hash;
    }

    private static LoginException validate(String displayName, String normalizedEmail, String password) {
        if (displayName.length() < 2 || displayName.length() > 100
                || displayName.chars().anyMatch(Character::isISOControl)) {
            return new LoginException(400, "invalid_name", "Enter a name of 2 to 100 characters.");
        }
        if (normalizedEmail.length() > 120 || !EMAIL.matcher(normalizedEmail).matches()) {
            return new LoginException(400, "invalid_email", "Enter a valid email address.");
        }
        if (password == null || password.length() < 10 || password.length() > 100 || password.isBlank()) {
            return new LoginException(400, "invalid_password", "Use a password of 10 to 100 characters.");
        }
        return null;
    }

    private static LoginException emailInUse() {
        return new LoginException(409, "email_in_use", "This email is already registered.");
    }

    private String accountId(String normalizedEmail) {
        try {
            return users.findByEmail(normalizedEmail).map(user -> user.getString("userId")).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String normalizeEmail(String email) {
        return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    }

    private void checkRate(String key) {
        if (attempts.getCount(key) >= MAX_ATTEMPTS) {
            throw new LoginException(429, "too_many_attempts", "Too many login attempts");
        }
    }
    private void recordFailure(String key) {
        attempts.incrementAndGet(key, Instant.now().plus(WINDOW_MINUTES, ChronoUnit.MINUTES));
    }

    public void logout(String sessionId) { sessions.delete(sessionId); }
}
