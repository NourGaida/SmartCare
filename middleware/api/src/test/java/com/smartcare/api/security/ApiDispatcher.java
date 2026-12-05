package com.smartcare.api.security;

import com.smartcare.api.security.ApiAuthorizationMatrix.Call;
import com.smartcare.core.security.AuthenticatedIdentity;
import com.smartcare.core.security.SecurityContract;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Proxy;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends one request the way RESTEasy does on the API WAR, without a server: SecurityFilter
 * first, then the resource method found by {@link RouteCatalog}, with its path, query, header,
 * cookie and body parameters bound by name. Undeclared query parameters are not bound, as in
 * JAX-RS. A parameter kind the dispatcher cannot bind fails the test instead of being skipped.
 */
final class ApiDispatcher {

    record Caller(String label, String sessionId, String csrfToken) {
    }

    record Result(int status, String body) {
    }

    static final Caller ANONYMOUS = new Caller("anonymous", null, null);
    private static final Pattern PARAMETER = Pattern.compile("\\{([^}/]+)}");

    private final Map<String, Method> routes;
    private final Map<Class<?>, Object> resources = new HashMap<>();
    private final SecurityFilter filter = new SecurityFilter();

    ApiDispatcher(Map<String, Method> routes, Map<String, AuthenticatedIdentity> sessions, Object... resources) {
        this.routes = routes;
        for (Object resource : resources) {
            this.resources.put(resourceClass(resource.getClass()), resource);
        }
        filter.setVerifier(sessionId -> sessions.containsKey(sessionId)
                ? IdentityVerifier.Verification.authenticated(sessions.get(sessionId))
                : IdentityVerifier.Verification.unauthenticated());
    }

    /** Sends the caller's own CSRF token, as the PWAs do. */
    Result send(String route, Caller caller, Call call) {
        return send(route, caller, call, caller.csrfToken());
    }

    /** Sends {@code csrfHeader} as the CSRF token, or no token when it is null. */
    Result send(String route, Caller caller, Call call, String csrfHeader) {
        Method method = routes.get(route);
        if (method == null) {
            throw new IllegalStateException("No such route in the code: " + route);
        }
        var ctx = new SecurityFilterTest.TestCtx(expand(RouteCatalog.template(route), call.path()), RouteCatalog.verb(route));
        if (caller.sessionId() != null) {
            ctx.cookie(caller.sessionId());
        }
        if (csrfHeader != null) {
            ctx.headers.putSingle(SecurityContract.CSRF_HEADER, csrfHeader);
        }
        filter.filter(ctx);
        if (ctx.aborted) {
            return new Result(ctx.abortStatus, String.valueOf(ctx.abortEntity));
        }
        Object resource = resources.get(method.getDeclaringClass());
        if (resource == null) {
            throw new IllegalStateException("The matrix has no instance of " + method.getDeclaringClass().getName());
        }
        try {
            Response response = (Response) method.invoke(resource, arguments(method, ctx, call));
            return new Result(response.getStatus(), body(response));
        } catch (InvocationTargetException e) {
            // RESTEasy would answer 500: record it as such so the matrix reports the route.
            return new Result(500, String.valueOf(e.getCause()));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Class<?> resourceClass(Class<?> type) {
        // A test subclass of a resource stands in for the resource class itself.
        if (type == null) {
            throw new IllegalArgumentException("Not a JAX-RS resource");
        }
        return type.isAnnotationPresent(jakarta.ws.rs.Path.class) ? type : resourceClass(type.getSuperclass());
    }

    private static Object[] arguments(Method method, SecurityFilterTest.TestCtx ctx, Call call) {
        Parameter[] parameters = method.getParameters();
        Object[] arguments = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            Parameter parameter = parameters[i];
            if (parameter.isAnnotationPresent(Context.class) && parameter.getType() == HttpServletRequest.class) {
                arguments[i] = request(ctx);
            } else if (parameter.getAnnotation(PathParam.class) instanceof PathParam path) {
                arguments[i] = call.path().get(path.value());
            } else if (parameter.getAnnotation(QueryParam.class) instanceof QueryParam query) {
                arguments[i] = call.query().get(query.value());
            } else if (parameter.getAnnotation(HeaderParam.class) instanceof HeaderParam header) {
                arguments[i] = ctx.getHeaderString(header.value());
            } else if (parameter.getAnnotation(CookieParam.class) instanceof CookieParam cookie) {
                Cookie value = ctx.getCookies().get(cookie.value());
                arguments[i] = value == null ? null : value.getValue();
            } else if (parameter.getType() == String.class && parameter.getAnnotations().length == 0) {
                arguments[i] = call.body();
            } else {
                throw new IllegalStateException("The matrix cannot bind " + parameter + " of " + method);
            }
        }
        return arguments;
    }

    /** JAX-RS request properties are servlet request attributes on WildFly. */
    private static HttpServletRequest request(SecurityFilterTest.TestCtx ctx) {
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getAttribute" -> ctx.getProperty((String) args[0]);
                    case "setAttribute" -> {
                        ctx.setProperty((String) args[0], args[1]);
                        yield null;
                    }
                    case "getHeader" -> ctx.getHeaderString((String) args[0]);
                    case "getRemoteAddr" -> "127.0.0.1";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "matrix request " + ctx.getMethod() + " " + ctx.getUriInfo().getPath();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    static String expand(String template, Map<String, String> values) {
        Matcher matcher = PARAMETER.matcher(template);
        StringBuilder path = new StringBuilder();
        while (matcher.find()) {
            String value = values.get(matcher.group(1));
            if (value == null) {
                throw new IllegalStateException("Missing path parameter " + matcher.group(1) + " for " + template);
            }
            matcher.appendReplacement(path, Matcher.quoteReplacement(URLEncoder.encode(value, StandardCharsets.UTF_8)));
        }
        matcher.appendTail(path);
        return path.toString();
    }

    static String body(Response response) {
        Object entity = response.getEntity();
        if (entity == null) {
            return "";
        }
        if (entity instanceof StreamingOutput output) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try {
                output.write(bytes);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return bytes.toString(StandardCharsets.UTF_8);
        }
        return entity.toString();
    }
}
