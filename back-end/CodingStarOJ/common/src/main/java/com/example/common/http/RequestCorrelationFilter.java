package com.example.common.http;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;

/** Import only in Servlet applications; the reactive gateway owns its request context separately. */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestCorrelationFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var values = Collections.list(request.getHeaders(ServiceHeaders.REQUEST_ID));
        String requestId = ServiceHeaders.requestId(values.size() == 1 ? values.getFirst() : null);
        response.setHeader(ServiceHeaders.REQUEST_ID, requestId);
        try (var ignored = MDC.putCloseable("requestId", requestId)) {
            try {
                chain.doFilter(request, response);
            } finally {
                log.info("requestId={} method={} path={} status={}", requestId, request.getMethod(),
                        request.getRequestURI(), response.getStatus());
            }
        }
    }
}
