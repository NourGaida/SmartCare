package com.smartcare.iam.web;

import com.smartcare.core.web.RequestIdServletFilter;
import jakarta.servlet.annotation.WebFilter;

/**
 * Request IDs for every IAM route (see {@link RequestIdServletFilter}). On introspection the
 * API forwards its own request ID, so both WARs log the same ID for one browser request.
 */
@WebFilter("/api/*")
public class RequestIdFilter extends RequestIdServletFilter {
}
