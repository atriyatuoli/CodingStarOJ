package com.example.common.auth;

import jakarta.servlet.http.HttpSession;

/** Stable session wire contract shared by Servlet business services, independent of their user models. */
public final class SessionIdentity {
    public static final String VERSION_ATTRIBUTE = "codingstar.auth.version";
    public static final String USER_ID_ATTRIBUTE = "codingstar.auth.userId";

    private SessionIdentity() {
    }

    public static void write(HttpSession session, long userId) {
        if (userId <= 0) throw new IllegalArgumentException("userId must be positive");
        session.setAttribute(VERSION_ATTRIBUTE, "1");
        session.setAttribute(USER_ID_ATTRIBUTE, Long.toString(userId));
    }

    public static Long readUserId(HttpSession session) {
        if (session == null || !"1".equals(session.getAttribute(VERSION_ATTRIBUTE))) return null;
        if (!(session.getAttribute(USER_ID_ATTRIBUTE) instanceof String value)) return null;
        try {
            long userId = Long.parseLong(value);
            return userId > 0 ? userId : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
