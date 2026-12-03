package com.example.common.web.auth;

import com.example.common.result.Result;
import com.example.common.exception.BusinessException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

/** Includes Spring Session's load/save filter, whose failures occur outside MVC exception handling. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 3)
@RequiredArgsConstructor
public class IdentityStoreFailureFilter extends OncePerRequestFilter {
    private final ObjectMapper mapper;

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (DataAccessException | SerializationException unavailable) {
            if (response.isCommitted()) throw unavailable;
            fail(response, "Session or identity store unavailable");
        } catch (BusinessException unavailable) {
            if (unavailable.getCode() != 503 || response.isCommitted()) throw unavailable;
            fail(response, unavailable.getMessage());
        }
    }

    private void fail(HttpServletResponse response, String message) throws IOException {
        response.resetBuffer();
        response.setStatus(503);
        response.setContentType("application/json");
        mapper.writeValue(response.getOutputStream(), Result.fail(503, message));
    }
}
