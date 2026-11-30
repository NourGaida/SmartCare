package com.smartcare.iam.session;

import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.Roles;
import com.smartcare.iam.persistence.UserRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;

import java.util.Optional;

/**
 * Resolves a session cookie to the identity IAM currently vouches for. The role and the
 * active flag are read from the user record on every call, so deactivating an account or
 * changing its role takes effect on the next request instead of at session expiry.
 */
@ApplicationScoped
public class IdentityService {

    private final SessionService sessions;
    private final UserRepository users;

    protected IdentityService() {
        this.sessions = null;
        this.users = null;
    }

    @Inject
    public IdentityService(SessionService sessions, UserRepository users) {
        this.sessions = sessions;
        this.users = users;
    }

    public Optional<CurrentIdentity> resolve(String sessionId) {
        Optional<Session> loaded = sessions.load(sessionId);
        if (loaded.isEmpty()) return Optional.empty();
        Session session = loaded.get();
        Document user = users.findByUserId(session.userId()).orElse(null);
        String role = user == null ? null : user.getString("role");
        if (user == null || !Boolean.TRUE.equals(user.get("active")) || !Roles.isKnown(role)) {
            sessions.delete(sessionId);
            return Optional.empty();
        }
        String displayName = user.get("displayName") instanceof String name && !name.isBlank() ? name : null;
        return Optional.of(new CurrentIdentity(
                new AuthenticatedIdentity(session.userId(), role, session.csrfToken(), session.expiresAt()),
                displayName));
    }

    public record CurrentIdentity(AuthenticatedIdentity identity, String displayName) {
    }
}
