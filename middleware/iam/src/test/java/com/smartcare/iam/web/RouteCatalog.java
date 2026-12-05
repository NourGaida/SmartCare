package com.smartcare.iam.web;

import jakarta.ws.rs.HttpMethod;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Every JAX-RS route of a WAR, found by reflection over its compiled classes (TASK 04 Phase C).
 * A copy of the API test helper: the two WARs share no test code.
 * A route is "VERB path", the path relative to the application base, without slashes at either
 * end: for example {@code POST auth/logout}. A method with {@code @Path}
 * but no HTTP method is a sub-resource locator and is listed as {@code LOCATOR path}, so the
 * guard test fails until the matrix learns how to cover it.
 */
final class RouteCatalog {

    private RouteCatalog() {
    }

    /** Scans the directory of compiled main classes that contains {@code anchor}. */
    static Map<String, Method> discover(Class<?> anchor) {
        Path root;
        try {
            root = Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
        if (!Files.isDirectory(root)) {
            throw new IllegalStateException("Expected the compiled classes in a directory, found " + root);
        }
        List<Class<?>> classes = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
                String relative = root.relativize(file).toString();
                String name = relative.substring(0, relative.length() - ".class".length()).replace(File.separatorChar, '.');
                classes.add(Class.forName(name, false, anchor.getClassLoader()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
        return routesOf(classes);
    }

    static Map<String, Method> routesOf(Collection<Class<?>> classes) {
        Map<String, Method> routes = new TreeMap<>();
        for (Class<?> type : classes) {
            jakarta.ws.rs.Path base = type.getAnnotation(jakarta.ws.rs.Path.class);
            if (base == null) {
                continue;
            }
            for (Method method : type.getMethods()) {
                String verb = httpMethod(method);
                jakarta.ws.rs.Path sub = method.getAnnotation(jakarta.ws.rs.Path.class);
                if (verb == null && sub == null) {
                    continue;
                }
                String key = (verb == null ? "LOCATOR" : verb) + " " + join(base.value(), sub == null ? "" : sub.value());
                Method previous = routes.put(key, method);
                if (previous != null) {
                    throw new IllegalStateException("Two methods serve " + key + ": " + previous + " and " + method);
                }
            }
        }
        return routes;
    }

    static String verb(String route) {
        return route.substring(0, route.indexOf(' '));
    }

    static String template(String route) {
        return route.substring(route.indexOf(' ') + 1);
    }

    private static String httpMethod(Method method) {
        for (Annotation annotation : method.getAnnotations()) {
            HttpMethod verb = annotation.annotationType().getAnnotation(HttpMethod.class);
            if (verb != null) {
                return verb.value();
            }
        }
        return null;
    }

    private static String join(String... parts) {
        return Arrays.stream(parts)
                .flatMap(part -> Arrays.stream(part.split("/")))
                .filter(segment -> !segment.isEmpty())
                .collect(Collectors.joining("/"));
    }
}
