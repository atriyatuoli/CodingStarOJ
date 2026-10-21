package com.example.server.auth;

import com.example.common.auth.SessionIdentity;
import com.example.pojo.enums.UserRole;
import com.example.server.mapper.UserMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Binds the session identity to the request thread and guarantees it is cleared afterwards.
 * <p>
 * This lives in a filter rather than {@link AuthInterceptor} because Spring skips an
 * interceptor's {@code afterCompletion} when its {@code preHandle} throws — which is exactly
 * what happens on a 401/403 — leaving the thread-local set on a pooled request thread.
 * A filter's {@code finally} always runs.
 */
@Component
@Order(0)
@RequiredArgsConstructor
public class AuthContextFilter extends OncePerRequestFilter {
    private final UserMapper userMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            var session = request.getSession(false);
            Long userId = SessionIdentity.readUserId(session);
            CurrentUser current = null;
            if (userId != null) {
                // The session identifies the account; current database facts decide its permissions.
                var user = userMapper.selectById(userId);
                UserRole role = user == null ? null : UserRole.from(user.getRole());
                if (role == null) session.invalidate();
                else current = new CurrentUser(user.getId(), user.getUsername(), user.getNickname(), role);
            }
            AuthContext.bind(current);
            chain.doFilter(request, response);
        } finally {
            AuthContext.clear();
        }
    }
}
