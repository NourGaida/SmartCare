package com.smartcare.iam.audit;

import com.mongodb.client.MongoDatabase;
import com.smartcare.core.audit.AuditEvent;
import com.smartcare.core.audit.AuditWriter;
import com.smartcare.core.persistence.MongoProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * The IAM audit trail (ADR-0015): the only IAM code that writes {@code audit_events}, insert
 * only. Signup, a successful login and logout change state: their event is written first, with
 * {@link #require}, and the action fails with 503 if it cannot be written. Login failures and
 * throttled logins are written with {@link #record} and never change the answer.
 */
@ApplicationScoped
public class AuditTrail extends AuditWriter {

    public static final String SIGNUP = "auth.signup";
    public static final String LOGIN_SUCCESS = "auth.login.success";
    public static final String LOGIN_FAILURE = "auth.login.failure";
    public static final String LOGIN_THROTTLED = "auth.login.throttled";
    public static final String LOGOUT = "auth.logout";

    protected AuditTrail() {
        super();
    }

    @Inject
    public AuditTrail(MongoProvider provider) {
        super(provider::database);
    }

    public AuditTrail(MongoDatabase database) {
        super(() -> database);
    }

    /**
     * An event about one account. The actor is the signed-in user, or null before sign-in; the
     * email address, password, session ID and tokens are never part of it.
     */
    public static AuditEvent account(String action, String actorUserId, String actorRole, String accountId, int status) {
        return AuditEvent.builder(AuditEvent.IAM, action).actor(actorUserId, actorRole)
                .target("account", accountId, null).build(status);
    }
}
