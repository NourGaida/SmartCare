package com.smartcare.core.persistence;

import com.mongodb.MongoCommandException;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;

import java.util.List;
import java.util.logging.Logger;

/**
 * The read-only {@code user_directory} view (decision D5, ADR-0017): {@code userId},
 * {@code displayName}, {@code role} and {@code active} of every user, nothing else. The API reads
 * patient names and roles here; its MongoDB account may only {@code find} on this view and has
 * no access to {@code users}, so it never sees a password hash or an e-mail address.
 *
 * <p>IAM owns it ({@link #ensure} runs in IAM's schema initializer); the deployment scripts also
 * create it with admin rights, so it exists before the API starts. Defined once in
 * deploy/mongo/user-directory.json.
 */
public final class UserDirectory {

    public static final String NAME = CollectionNames.USER_DIRECTORY;
    public static final List<String> FIELDS = List.of("userId", "displayName", "role", "active");
    private static final Logger LOG = Logger.getLogger(UserDirectory.class.getName());

    private UserDirectory() {
    }

    public static void ensure(MongoDatabase database) {
        Document definition = MongoDefinitions.load(MongoDefinitions.USER_DIRECTORY);
        String viewOn = definition.getString("viewOn");
        List<Document> pipeline = definition.getList("pipeline", Document.class);
        try {
            database.createView(NAME, viewOn, pipeline);
            LOG.info("Created view '" + NAME + "' on '" + viewOn + "'");
        } catch (MongoCommandException e) {
            if (e.getErrorCode() == MongoDefinitions.UNAUTHORIZED) {
                LOG.fine(NAME + " is managed by the deployment.");
                return;
            }
            if (e.getErrorCode() != MongoDefinitions.NAMESPACE_EXISTS) {
                throw e;
            }
            try {
                database.runCommand(new Document("collMod", NAME).append("viewOn", viewOn).append("pipeline", pipeline));
            } catch (MongoCommandException denied) {
                if (denied.getErrorCode() != MongoDefinitions.UNAUTHORIZED) {
                    throw denied;
                }
                LOG.warning("Cannot update the definition of view '" + NAME + "'; deploy/scripts/mongo-accounts.sh does.");
            }
        }
    }
}
