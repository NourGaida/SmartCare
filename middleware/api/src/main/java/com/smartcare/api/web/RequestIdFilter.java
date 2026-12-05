package com.smartcare.api.web;

import com.smartcare.core.web.RequestIdServletFilter;
import jakarta.servlet.annotation.WebFilter;

/** Request IDs for every API route (see {@link RequestIdServletFilter}). */
@WebFilter("/api/*")
public class RequestIdFilter extends RequestIdServletFilter {
}
