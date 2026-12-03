package com.example.common.runtime;

import com.example.common.properties.RuntimeProperties;
import lombok.RequiredArgsConstructor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/** Operator credentials never establish a browser identity or authorize an upstream route. */
@RequiredArgsConstructor
public class RuntimeAccess {
    public static final String TOKEN_HEADER = "X-Runtime-Token";
    public static final String INSTANCE_HEADER = "X-Runtime-Instance";
    private final RuntimeProperties properties;

    public boolean authorized(boolean loopback, List<String> supplied) {
        return loopback && properties.isEnabled() && supplied != null && supplied.size() == 1
                && MessageDigest.isEqual(properties.getToken().getBytes(StandardCharsets.UTF_8),
                supplied.getFirst().getBytes(StandardCharsets.UTF_8));
    }

    public boolean matchesInstance(String supplied) { return properties.getInstanceId().equals(supplied); }

    public static boolean management(String path) { return path.equals("/actuator") || path.startsWith("/actuator/"); }

    public static boolean health(String path, String method) {
        return (method.equals("GET") || method.equals("HEAD"))
                && (path.equals("/actuator/health") || path.startsWith("/actuator/health/"));
    }

    public static boolean operatorPath(String path, String method) {
        return method.equals("GET") && (path.equals("/actuator/codingstar") || path.equals("/actuator/metrics")
                || path.matches("/actuator/metrics/[A-Za-z0-9._-]+"))
                || method.equals("POST") && path.equals("/actuator/shutdown");
    }
}
