package com.example.common.runtime;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Collections;

@RequiredArgsConstructor
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RuntimeAccessFilter extends OncePerRequestFilter {
    private final RuntimeAccess access;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath();
        if (!RuntimeAccess.management(path) || RuntimeAccess.health(path, request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        boolean local = InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress();
        int error = !RuntimeAccess.operatorPath(path, request.getMethod())
                || !access.authorized(local, Collections.list(request.getHeaders(RuntimeAccess.TOKEN_HEADER))) ? 404
                : path.equals("/actuator/shutdown") && !access.matchesInstance(request.getHeader(RuntimeAccess.INSTANCE_HEADER)) ? 409 : 0;
        if (error != 0) {
            response.setStatus(error);
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":" + error + ",\"message\":\"Runtime operation rejected\",\"data\":null}");
            return;
        }
        chain.doFilter(request, response);
    }
}
