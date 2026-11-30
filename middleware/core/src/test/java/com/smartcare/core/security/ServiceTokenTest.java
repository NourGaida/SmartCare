package com.smartcare.core.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ServiceTokenTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    @Test
    void tooShortOrMissingTokenKeepsTheEndpointClosed() {
        for (String raw : new String[] {null, "", "   ", "short-secret"}) {
            ServiceToken token = ServiceToken.of(raw);
            assertFalse(token.isConfigured());
            assertFalse(token.matches(raw));
            assertFalse(token.matches(""));
        }
    }

    @Test
    void configuredTokenMatchesOnlyTheExactValue() {
        ServiceToken token = ServiceToken.of("  " + SECRET + "\n");
        assertTrue(token.isConfigured());
        assertTrue(token.matches(SECRET));
        assertFalse(token.matches(SECRET + "x"));
        assertFalse(token.matches(SECRET.toUpperCase()));
        assertFalse(token.matches(null));
    }

    @Test
    void csrfComparisonRejectsNullAndDifferentValues() {
        assertTrue(Csrf.matches("abc", "abc"));
        assertFalse(Csrf.matches("abc", "abd"));
        assertFalse(Csrf.matches(null, "abc"));
        assertFalse(Csrf.matches("abc", null));
    }
}
