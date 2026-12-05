package com.smartcare.core.web;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestContextTest {

    @Test
    void aValidIncomingRequestIdIsKeptLowerCase() {
        assertEquals("0f8fad5b-d9cb-469f-a165-70867728950e", RequestContext.requestId("0F8FAD5B-D9CB-469F-A165-70867728950E"));
        assertEquals("0123456789abcdef0123456789abcdef", RequestContext.requestId(" 0123456789ABCDEF0123456789ABCDEF "));
    }

    @Test
    void anythingElseIsReplacedByANewRandomId() {
        for (String forged : List.of("", "abc", "0123456789abcdef0123456789abcdef0", "0f8fad5b-d9cb-469f-a165-70867728950e\nX: 1",
                "<script>", "0123456789abcdef0123456789abcdeg")) {
            String id = RequestContext.requestId(forged);
            assertTrue(RequestContext.isValidRequestId(id), forged);
            assertNotEquals(forged.strip().toLowerCase(), id);
        }
        assertNotEquals(RequestContext.requestId(null), RequestContext.requestId(null));
    }

    @Test
    void theClientIsAShortNameOrWebOrUnknown() {
        assertEquals("web", RequestContext.client(null));
        assertEquals("web", RequestContext.client("  "));
        assertEquals("backoffice-pwa", RequestContext.client("Backoffice-PWA"));
        assertEquals("unknown", RequestContext.client("x".repeat(33)));
        assertEquals("unknown", RequestContext.client("evil\"client"));
    }

    @Test
    void theThreadCarriesTheIdWhileTheRequestRunsAndGetsItsNameBack() {
        Thread thread = Thread.currentThread();
        String name = thread.getName();
        try (RequestContext.Scope outer = RequestContext.open("0123456789abcdef0123456789abcdef", "mobile")) {
            assertEquals("0123456789abcdef0123456789abcdef", RequestContext.current().orElseThrow().requestId());
            assertEquals("mobile", RequestContext.current().orElseThrow().client());
            assertTrue(thread.getName().endsWith(" rid=0123456789abcdef0123456789abcdef"), thread.getName());
            try (RequestContext.Scope inner = RequestContext.open(null, null)) {
                assertNotEquals("0123456789abcdef0123456789abcdef", RequestContext.current().orElseThrow().requestId());
            }
            assertEquals("0123456789abcdef0123456789abcdef", RequestContext.current().orElseThrow().requestId());
        }
        assertTrue(RequestContext.current().isEmpty());
        assertEquals(name, thread.getName());
    }
}
