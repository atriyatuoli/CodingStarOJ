package com.example.common.http;

import org.slf4j.MDC;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Public correlation values are diagnostic only; internal headers never establish a browser identity. */
public final class ServiceHeaders {
    public static final String REQUEST_ID = "X-Request-Id";
    public static final String INTERNAL_CALLER = "X-Internal-Caller";
    public static final String INTERNAL_TOKEN = "X-Internal-Token";
    public static final String GATEWAY_TOKEN = "X-Internal-Gateway-Token";
    public static final String GATEWAY_CLIENT_IP = "X-Internal-Client-IP";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    private ServiceHeaders() {
    }

    public static String requestId(String supplied) {
        return supplied != null && SAFE_ID.matcher(supplied).matches() ? supplied : UUID.randomUUID().toString();
    }

    public static String currentRequestId() {
        return requestId(MDC.get("requestId"));
    }

    public static boolean isReservedAtPublicEntry(String header) {
        String name = header.toLowerCase(Locale.ROOT);
        return name.startsWith("x-internal-") || name.startsWith("x-user-") || name.startsWith("x-auth-")
                || name.startsWith("x-runtime-")
                || name.startsWith("x-caller-") || name.startsWith("x-agent-") || name.startsWith("x-judge-")
                || name.startsWith("x-forwarded-") || name.equals("forwarded") || name.equals("x-real-ip");
    }
}
