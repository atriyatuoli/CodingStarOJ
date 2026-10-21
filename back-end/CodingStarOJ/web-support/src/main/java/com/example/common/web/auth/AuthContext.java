package com.example.common.web.auth;

/**
 * Exposes the verified, current user to services for the duration of one request.
 */
public final class AuthContext {
    private static final ThreadLocal<CurrentUser> CURRENT = new ThreadLocal<>();

    private AuthContext() {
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
