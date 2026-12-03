package com.example.judge.web;

import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.example.common.result.Result;
import com.example.judge.api.SandboxExecutionService;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Authenticate before parsing bodies; bound both node concurrency and streamed request size. */
@Component
public class ExecutionAccessFilter extends OncePerRequestFilter {
    private final byte[] token;
    private final Semaphore slots;
    private final int maxBytes;
    private final ObjectMapper mapper;

    public ExecutionAccessFilter(JudgeServiceProperties service, JudgeProperties judge, ObjectMapper mapper) {
        if (service.getToken().isBlank() || service.getToken().contains("\n") || service.getToken().contains("\r")) {
            throw new IllegalStateException("JUDGE_SERVICE_TOKEN is required");
        }
        if (service.getMaxMessageBytes() < 1024 || service.getMaxMessageBytes() > 128 * 1024 * 1024) {
            throw new IllegalStateException("Judge message limit must be between 1 KiB and 128 MiB");
        }
        this.token = service.getToken().getBytes(StandardCharsets.UTF_8);
        this.slots = new Semaphore(Math.max(1, judge.getMaxConcurrentJobs()), true);
        this.maxBytes = service.getMaxMessageBytes();
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (com.example.common.runtime.RuntimeAccess.management(request.getServletPath())) {
            // RuntimeAccessFilter independently authenticates local operator requests.
            chain.doFilter(request, response);
            return;
        }
        if (("/health".equals(path) || "/actuator/health".equals(path) || path.startsWith("/actuator/health/"))
                && "GET".equals(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        String supplied = request.getHeader(SandboxExecutionService.TOKEN_HEADER);
        if (supplied == null || !MessageDigest.isEqual(token, supplied.getBytes(StandardCharsets.UTF_8))) {
            fail(response, 401, "Unauthorized");
            return;
        }
        String protocol = path.startsWith("/internal/v2/") ? SandboxExecutionService.CURRENT_VERSION : SandboxExecutionService.VERSION;
        response.setHeader("X-Judge-Protocol", protocol);
        if (!protocol.equals(request.getHeader("X-Judge-Protocol"))) {
            fail(response, 409, "Unsupported execution protocol");
            return;
        }
        if (request.getContentLengthLong() > maxBytes) {
            fail(response, 413, "Execution request exceeds the byte limit");
            return;
        }
        if (!"POST".equals(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        boolean acquired = false;
        try {
            String workload = request.getHeader(SandboxExecutionService.WORKLOAD_HEADER);
            if (SandboxExecutionService.COACH_WORKLOAD.equals(workload) || SandboxExecutionService.SELF_RUN_WORKLOAD.equals(workload)) {
                // The timed overload honors waiting ordinary jobs, even at a zero timeout.
                acquired = slots.tryAcquire(2, 0, TimeUnit.SECONDS);
                if (acquired) slots.release();
            } else {
                acquired = slots.tryAcquire(30, TimeUnit.SECONDS);
            }
            if (!acquired) {
                fail(response, 429, "Execution capacity exhausted");
                return;
            }
            chain.doFilter(bounded(request), response);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            fail(response, 503, "Execution interrupted");
        } finally {
            if (acquired) slots.release();
        }
    }

    private HttpServletRequest bounded(HttpServletRequest request) throws IOException {
        ServletInputStream input = request.getInputStream();
        return new HttpServletRequestWrapper(request) {
            private final ServletInputStream limited = new ServletInputStream() {
                private long count;
                private void consumed(int amount) throws IOException {
                    if (amount > 0 && (count += amount) > maxBytes) throw new IOException("Execution request exceeds the byte limit");
                }
                @Override public int read() throws IOException { int value = input.read(); consumed(value < 0 ? 0 : 1); return value; }
                @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                    int size = input.read(bytes, offset, (int) Math.min(length, maxBytes - count + 1));
                    consumed(size);
                    return size;
                }
                @Override public boolean isFinished() { return input.isFinished(); }
                @Override public boolean isReady() { return input.isReady(); }
                @Override public void setReadListener(ReadListener listener) { input.setReadListener(listener); }
            };
            @Override public ServletInputStream getInputStream() { return limited; }
        };
    }

    private void fail(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        mapper.writeValue(response.getOutputStream(), Result.fail(status, message));
    }
}
