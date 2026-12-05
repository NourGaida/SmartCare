package com.smartcare.core.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * Gives every request a request ID (TASK 04 Phase D): the incoming {@code X-Request-Id} when it
 * is a UUID or 32 hexadecimal characters, otherwise a new UUID. The ID is returned in the
 * {@code X-Request-Id} response header, set before the response is committed, and is available
 * through {@link RequestContext} while the request runs. Not registered here: each WAR
 * registers a subclass with {@code @WebFilter("/api/*")}, so the shared jar stays passive.
 */
public abstract class RequestIdServletFilter extends HttpFilter {

    @Override
    protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        try (RequestContext.Scope scope = RequestContext.open(request.getHeader(RequestContext.REQUEST_ID_HEADER),
                request.getHeader(RequestContext.CLIENT_HEADER))) {
            response.setHeader(RequestContext.REQUEST_ID_HEADER, RequestContext.current().orElseThrow().requestId());
            chain.doFilter(request, response);
        }
    }
}
