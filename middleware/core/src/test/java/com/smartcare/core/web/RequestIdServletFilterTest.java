package com.smartcare.core.web;

import com.smartcare.core.audit.AuditEvent;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestIdServletFilterTest {

    private final Map<String, String> responseHeaders = new HashMap<>();
    private final List<String> seen = new ArrayList<>();

    @Test
    void aValidIdIsReturnedAndUsedByEveryAuditEventOfTheRequest() throws Exception {
        run("0f8fad5b-d9cb-469f-a165-70867728950e");
        assertEquals("0f8fad5b-d9cb-469f-a165-70867728950e", responseHeaders.get("X-Request-Id"));
        // Inside the request: the context, the thread name and an audit event all carry the header's ID.
        assertEquals(List.of("0f8fad5b-d9cb-469f-a165-70867728950e", "true", "0f8fad5b-d9cb-469f-a165-70867728950e"), seen);
        assertTrue(RequestContext.current().isEmpty());
    }

    @Test
    void aMissingOrInvalidIdIsReplacedAndTheReplacementIsReturned() throws Exception {
        run("not a request id");
        String issued = responseHeaders.get("X-Request-Id");
        assertTrue(RequestContext.isValidRequestId(issued), issued);
        assertEquals(List.of(issued, "true", issued), seen);
    }

    private void run(String requestId) throws Exception {
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getHeader" -> "X-Request-Id".equals(args[0]) ? requestId : null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        HttpServletResponse response = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {HttpServletResponse.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "setHeader" -> responseHeaders.put((String) args[0], (String) args[1]);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        FilterChain chain = (req, res) -> {
            String id = RequestContext.current().orElseThrow().requestId();
            seen.add(id);
            seen.add(String.valueOf(Thread.currentThread().getName().endsWith(" rid=" + id)));
            seen.add(AuditEvent.builder(AuditEvent.API, "alerts.read").build(200).requestId());
        };
        new RequestIdServletFilter() { }.doFilter(request, response, chain);
    }
}
