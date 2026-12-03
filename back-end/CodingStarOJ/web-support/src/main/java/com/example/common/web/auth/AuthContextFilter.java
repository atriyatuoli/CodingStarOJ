package com.example.common.web.auth;

import com.example.common.auth.SessionIdentity;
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
    private final UserIdentityDirectory userIdentities;

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            var session = request.getSession(false);
            Long userId = SessionIdentity.readUserId(session);
            CurrentUser current = null;
            if (userId != null) {
                // The session identifies the account; its owner supplies current permissions.
                current = userIdentities.findIdentity(userId);
                if (current == null) session.invalidate();
            }
            AuthContext.bind(current);
            chain.doFilter(request, response);
        } finally {
            AuthContext.clear();
        }
    }
}
