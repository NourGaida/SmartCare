package com.smartcare.iam.auth;

public interface PasswordHasher {
    String hash(String password);
    boolean verify(String password, String encodedHash);

    /** True when a verified hash should be replaced by a new one, for example an older iteration count. */
    default boolean needsRehash(String encodedHash) {
        return false;
    }
}
