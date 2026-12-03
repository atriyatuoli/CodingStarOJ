package com.example.common.web.auth;

import com.example.common.exception.BusinessException;
import com.example.pojo.enums.UserRole;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Arrays;

/**
 * Enforces {@link RequireRole} on the resolved handler. The identity itself is bound to the
 * thread earlier by {@link AuthContextFilter}.
 * <p>
 * Authorization is deny-by-default for annotated handlers: an endpoint marked
 * {@code @RequireRole} rejects anonymous callers, and one that names roles rejects
 * every role not listed.
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        RequireRole requirement = handlerMethod.getMethodAnnotation(RequireRole.class);
        if (requirement == null) {
            requirement = handlerMethod.getBeanType().getAnnotation(RequireRole.class);
        }
        if (requirement == null) {
            return true;
        }

        CurrentUser user = AuthContext.current();
        if (user == null) {
            throw new BusinessException(401, "Login required");
        }
        UserRole[] allowed = requirement.value();
        if (allowed.length > 0 && Arrays.stream(allowed).noneMatch(role -> role == user.role())) {
            throw new BusinessException(403, "This action requires role: " + Arrays.toString(allowed));
        }
        return true;
    }
}
