package com.smartcare.iam.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {

    // A low count keeps these tests fast; one test below checks the production count.
    private static final int TEST_ITERATIONS = 1_000;

    @Test
    void hashAndVerifyRoundTrip() {
        PasswordHasher hasher = new Pbkdf2PasswordHasher(TEST_ITERATIONS);
        String hash = hasher.hash("correct horse battery staple");
        assertNotNull(hash);
        assertTrue(hash.startsWith("pbkdf2$PBKDF2WithHmacSHA256$1000$"));
        assertTrue(hasher.verify("correct horse battery staple", hash));
        assertFalse(hasher.verify("wrong password", hash));
    }

    @Test
    void samePasswordProducesDifferentHashes() {
        PasswordHasher hasher = new Pbkdf2PasswordHasher(TEST_ITERATIONS);
        String a = hasher.hash("secret");
        String b = hasher.hash("secret");
        assertNotEquals(a, b);
        assertTrue(hasher.verify("secret", a));
        assertTrue(hasher.verify("secret", b));
    }

    @Test
    void newHashesUseTheOwaspCountOf600000() {
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher();
        assertEquals(600_000, hasher.iterations());
        String hash = hasher.hash("secret");
        assertTrue(hash.startsWith("pbkdf2$PBKDF2WithHmacSHA256$600000$"), hash);
        assertTrue(hasher.verify("secret", hash));
        assertFalse(hasher.needsRehash(hash));
    }

    @Test
    void anOlderCountStillVerifiesAndIsReportedForAnUpgrade() {
        String older = new Pbkdf2PasswordHasher(TEST_ITERATIONS).hash("secret");
        Pbkdf2PasswordHasher current = new Pbkdf2PasswordHasher(2 * TEST_ITERATIONS);
        assertTrue(current.verify("secret", older));
        assertTrue(current.needsRehash(older));
        assertFalse(current.needsRehash(current.hash("secret")));
        // Never downgraded: a hasher with a lower count leaves a stronger hash alone.
        assertFalse(new Pbkdf2PasswordHasher(TEST_ITERATIONS / 2).needsRehash(older));
    }

    @Test
    void malformedHashesNeitherVerifyNorAskForAnUpgrade() {
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher(TEST_ITERATIONS);
        for (String bad : new String[] {null, "", "plain", "pbkdf2$PBKDF2WithHmacSHA256$x$AA==$AA==",
                "pbkdf2$PBKDF2WithHmacSHA256$0$AA==$AA==", "pbkdf2$PBKDF2WithHmacSHA256$1000$not base64$AA=="}) {
            assertFalse(hasher.verify("secret", bad), String.valueOf(bad));
        }
        assertFalse(hasher.needsRehash(null));
        assertFalse(hasher.needsRehash("plain"));
        assertThrows(IllegalArgumentException.class, () -> new Pbkdf2PasswordHasher(0));
    }
}
