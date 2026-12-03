package com.example.common.web.auth;

import com.example.pojo.enums.UserRole;

/**
 * Identity of the caller for the current request, resolved from the HTTP session
 * by {@link AuthContextFilter}. Never populated from client-supplied request bodies.
 */
public record CurrentUser(Long userId, String username, String nickname, UserRole role) {
    public boolean isTeacher() {
        return role == UserRole.TEACHER;
    }
}
