package com.example.problem.ai;

import com.example.common.http.LimitedHttpBodySubscriber;
import com.example.common.properties.AiGenerationProperties;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/** One POST, no redirects/retries, and a deadline covering headers and the complete bounded body. */
final class AiAgentTransport {
    private final AiGenerationProperties properties;
    private final HttpClient client;

    AiAgentTransport(AiGenerationProperties properties) {
        this.properties = properties;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    HttpResponse<byte[]> post(URI endpoint, String payload) {
        var request = HttpRequest.newBuilder(endpoint)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        var call = AiInvocation.current();
        int extra = call != null && call.checkpoint() != null ? ProblemCheckpoint.MAX_BYTES + 64 : 0;
        return exchange(request, Math.addExact(properties.getMaxResponseBytes(), extra),
                Math.max(1, properties.getTimeoutSeconds()) * 1000L);
    }

    HttpResponse<byte[]> get(URI endpoint, int limit, long timeoutMs) {
        return exchange(HttpRequest.newBuilder(endpoint).GET(), limit, timeoutMs);
    }

    HttpResponse<byte[]> progress(URI endpoint, AiInvocation invocation, int saved) {
        var request = HttpRequest.newBuilder(endpoint).header("X-AI-Saved-Events", Integer.toString(saved)).GET();
        invocation.apply(request);
        return exchange(request, 65536 + ProblemCheckpoint.MAX_BYTES, Math.min(1500, invocation.remainingMs()));
    }

    private HttpResponse<byte[]> exchange(HttpRequest.Builder request, int limit, long timeoutMs) {
        if (properties.getAgentToken() == null || properties.getAgentToken().isBlank()) {
            throw new IllegalStateException("AI agent token is not configured");
        }
        AiInvocation invocation = "POST".equals(request.build().method()) ? AiInvocation.current() : null;
        if (invocation != null) {
            timeoutMs = Math.min(timeoutMs, invocation.remainingMs());
            invocation.apply(request);
        }
        var received = new AtomicReference<HttpResponse.ResponseInfo>();
        var future = client.sendAsync(request.timeout(Duration.ofMillis(timeoutMs))
                .header(com.example.common.http.ServiceHeaders.REQUEST_ID, com.example.common.http.ServiceHeaders.currentRequestId())
                .header("X-Agent-Token", properties.getAgentToken()).build(), info -> {
            received.set(info);
            if (info.statusCode() == 429) {
                return HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofInputStream(), input -> {
                    try { input.close(); } catch (java.io.IOException ignored) { }
                    return new byte[0];
                });
            }
            return new LimitedHttpBodySubscriber(limit);
        });
        try {
            var response = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (invocation != null && response.statusCode() < 500) invocation.verify(response.headers());
            if (response.statusCode() == 429) throw new AiAgentCallException(429,
                    "AI agent capacity is unavailable", AiAgentCallException.Outcome.NOT_ACCEPTED);
            if (response.statusCode() == 408 && invocation != null) {
                throw new AiAgentCallException(408, "Agent rejected an expired invocation", AiAgentCallException.Outcome.EXPIRED);
            }
            return response;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unknown("AI agent request interrupted");
        } catch (TimeoutException timeout) {
            throw unknown("AI agent response deadline reached");
        } catch (ExecutionException failed) {
            var info = received.get();
            if (info != null && info.statusCode() == 429) {
                if (invocation != null) invocation.verify(info.headers());
                throw new AiAgentCallException(429, "AI agent capacity is unavailable", AiAgentCallException.Outcome.NOT_ACCEPTED);
            }
            if (info != null && info.statusCode() >= 500) throw unknown("AI agent request failed with HTTP " + info.statusCode());
            if (failed.getCause() instanceof java.io.IOException io && io.getMessage() != null
                    && io.getMessage().contains("byte limit")) {
                throw new IllegalStateException("AI agent response exceeds the configured byte limit of " + limit + " bytes", io);
            }
            throw unknown("AI agent response was not confirmed");
        } finally {
            if (!future.isDone()) future.cancel(true);
        }
    }

    private static AiAgentCallException unknown(String message) {
        return new AiAgentCallException(504, message, AiAgentCallException.Outcome.UNKNOWN);
    }
}
