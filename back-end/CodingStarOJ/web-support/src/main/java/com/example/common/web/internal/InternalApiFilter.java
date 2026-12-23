package com.example.common.web.internal;

import com.example.common.http.ServiceHeaders;
import com.example.common.properties.InternalApiProperties;
import com.example.common.result.Result;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;

/** Authenticates a service caller only; it never creates a user or grants a teacher role. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@RequiredArgsConstructor
public class InternalApiFilter extends OncePerRequestFilter {
    private final InternalApiProperties properties;
    private final ObjectMapper mapper;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = StringUtils.cleanPath(UrlPathHelper.defaultInstance.getPathWithinApplication(request));
        return !path.equals("/internal") && !path.startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var callers = Collections.list(request.getHeaders(ServiceHeaders.INTERNAL_CALLER));
        var tokens = Collections.list(request.getHeaders(ServiceHeaders.INTERNAL_TOKEN));
        String expected = callers.size() == 1 ? properties.getCallerTokens().get(callers.getFirst()) : null;
        if (callers.size() == 1 && ("oj-coach".equals(callers.getFirst()) || "oj-assignment".equals(callers.getFirst()))) {
            String path = StringUtils.cleanPath(UrlPathHelper.defaultInstance.getPathWithinApplication(request));
            boolean identity = "GET".equals(request.getMethod()) && path.matches("/internal/v1/users/[1-9][0-9]*/identity");
            if ("oj-assignment".equals(callers.getFirst())) {
                boolean directory = "POST".equals(request.getMethod())
                        && (path.equals("/internal/coach/users/students") || path.equals("/internal/coach/problems/assignment-targets"));
                expected = identity || directory ? properties.getAssignmentToken() : null;
            } else {
                boolean restriction = "GET".equals(request.getMethod()) && path.equals("/internal/assignments/restriction");
                expected = path.startsWith("/internal/coach/") || identity || restriction ? properties.getCoachToken() : null;
            }
        }
        if (expected == null || expected.isBlank() || tokens.size() != 1
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), tokens.getFirst().getBytes(StandardCharsets.UTF_8))) {
            response.setStatus(401);
            response.setContentType("application/json");
            mapper.writeValue(response.getOutputStream(), Result.fail(401, "Unauthorized internal caller"));
            return;
        }
        chain.doFilter(request, response);
    }
}
