package com.smartcare.iam.auth;

import jakarta.enterprise.context.ApplicationScoped;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * PBKDF2-HMAC-SHA256 with a 16-byte random salt and a 256-bit key. The encoded hash keeps its
 * own iteration count ({@code pbkdf2$PBKDF2WithHmacSHA256$<iterations>$<salt>$<key>}), so a hash
 * made with an older count still verifies, and {@link #needsRehash} reports it for an upgrade.
 */
@ApplicationScoped
public class Pbkdf2PasswordHasher implements PasswordHasher {

    static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    /** The OWASP Password Storage Cheat Sheet count for PBKDF2-HMAC-SHA256 (TASK 04). */
    public static final int ITERATIONS = 600_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private final SecureRandom random = new SecureRandom();
    private final int iterations;

    public Pbkdf2PasswordHasher() {
        this(ITERATIONS);
    }

    /** Tests pass a lower count so the suite stays fast on a small machine; production never does. */
    public Pbkdf2PasswordHasher(int iterations) {
        if (iterations < 1) {
            throw new IllegalArgumentException("iterations must be positive");
        }
        this.iterations = iterations;
    }

    /** The count new hashes are made with. */
    public int iterations() {
        return iterations;
    }

    @Override
    public String hash(String password) {
        if (password == null) {
            throw new IllegalArgumentException("password is required");
        }
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        byte[] derived = derive(password.toCharArray(), salt, iterations, KEY_BITS);
        return "pbkdf2$" + ALGORITHM + "$" + iterations + "$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(derived);
    }

    @Override
    public boolean verify(String password, String encodedHash) {
        if (password == null || encodedHash == null) {
            return false;
        }
        String[] parts = encodedHash.split("\\$");
        if (parts.length != 5 || !"pbkdf2".equals(parts[0])) {
            return false;
        }
        int count = count(parts);
        if (count < 1) {
            return false;
        }
        byte[] salt;
        byte[] expected;
        try {
            salt = Base64.getDecoder().decode(parts[3]);
            expected = Base64.getDecoder().decode(parts[4]);
        } catch (IllegalArgumentException e) {
            return false;
        }
        byte[] actual = derive(password.toCharArray(), salt, count, expected.length * 8);
        return MessageDigest.isEqual(expected, actual);
    }

    /** True for a well-formed hash made with fewer iterations than this hasher uses, or another algorithm. */
    @Override
    public boolean needsRehash(String encodedHash) {
        if (encodedHash == null) {
            return false;
        }
        String[] parts = encodedHash.split("\\$");
        if (parts.length != 5 || !"pbkdf2".equals(parts[0])) {
            return false;
        }
        return !ALGORITHM.equals(parts[1]) || count(parts) < iterations;
    }

    private static int count(String[] parts) {
        try {
            return Integer.parseInt(parts[2]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations, int keyBits) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyBits);
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to hash password", e);
        }
    }
}
