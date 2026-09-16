package com.example.server.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * Reads and writes the authenticated identity held in the HTTP session, and exposes it
 * to services for the duration of a request via a thread-local.
 */
public final class AuthContext {
    public static final String SESSION_KEY = "CODINGSTAR_CURRENT_USER";

    private static final ThreadLocal<CurrentUser> CURRENT = new ThreadLocal<>();

    private AuthContext() {
    }

    public static CurrentUser fromSession(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) return null;
        Object value = session.getAttribute(SESSION_KEY);
        return value instanceof CurrentUser user ? user : null;
    }

    public static void bind(CurrentUser user) {
        CURRENT.set(user);
    }

    public static void clear() {
        CURRENT.remove();
    }

    /**
     * @return the caller for the current request, or null when unauthenticated.
     */
    public static CurrentUser current() {
        return CURRENT.get();
    }
}
