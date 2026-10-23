package com.example.server.judge;

import com.example.common.properties.JudgeServiceProperties;
import com.example.common.http.ServiceHeaders;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.JacksonException;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Core-side adapter. Docker and its control-plane credentials are absent from this application. */
@Component
@Slf4j
public class JudgeServiceClient implements SandboxExecutionService {
    private final JudgeServiceProperties properties;
    private final ObjectMapper mapper;
    private final JsonFactory responseJsonFactory;
    private final HttpClient client;
    private final LoadBalancerClient loadBalancer;

    public JudgeServiceClient(JudgeServiceProperties properties, ObjectMapper mapper) {
        this(properties, mapper, null);
    }

    @Autowired
    public JudgeServiceClient(JudgeServiceProperties properties, ObjectMapper mapper, LoadBalancerClient loadBalancer) {
        this.properties = properties;
        this.loadBalancer = loadBalancer;
        // Base64 artifacts can exceed Jackson's default 20M-character string limit.
        // Keep this private-protocol limit separate from the public API's mapper.
        this.mapper = mapper;
        this.responseJsonFactory = JsonFactory.builder().streamReadConstraints(StreamReadConstraints.builder()
                .maxStringLength(properties.getMaxMessageBytes()).maxNestingDepth(32).build()).build();
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public void requireReady() {
        JsonNode health = exchange(apiPath("health"), null, JsonNode.class, null);
        if (!"READY".equals(health.path("status").asText())) {
            throw new IllegalStateException("Judge service is not ready");
        }
    }

    @Override
    public Compilation compile(String owner, Language language, String sourceCode) {
        return compile(ExecutionAttempt.verification(owner), language, sourceCode);
    }

    @Override
    public Compilation compile(ExecutionAttempt attempt, Language language, String sourceCode) {
        var call = new ExecutionCall(attempt, UUID.randomUUID().toString());
        Object payload = isV2() ? new CompileRequestV2(call, language, sourceCode)
                : new CompileRequest(attempt.taskId(), language, sourceCode);
        Compilation result = exchange(apiPath("compilations"), payload, Compilation.class, call);
        if (result.success() && (result.program() == null || result.program().language() != language
                || result.program().artifact().length == 0
                || !(language == Language.CPP17 ? "/work" : "/").equals(result.program().artifactUploadPath()))) {
            throw invalidResponse(call);
        }
        return result;
    }

    @Override
    public RunResult run(String owner, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        return run(ExecutionAttempt.verification(owner), program, input, timeLimitMs, memoryLimitMb);
    }

    @Override
    public RunResult run(ExecutionAttempt attempt, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        var call = new ExecutionCall(attempt, UUID.randomUUID().toString());
        Object payload = isV2() ? new RunRequestV2(call, program, input, timeLimitMs, memoryLimitMb)
                : new RunRequest(attempt.taskId(), program, input, timeLimitMs, memoryLimitMb);
        return exchange(apiPath("runs"), payload, RunResult.class, call);
    }

    private boolean isV2() { return CURRENT_VERSION.equals(properties.getProtocol()); }

    private String apiPath(String operation) {
        if (!isV2() && !VERSION.equals(properties.getProtocol())) {
            throw new IllegalStateException("Judge service configuration is invalid");
        }
        return "/internal/" + (isV2() ? "v2/" : "v1/") + operation;
    }

    private <T> T exchange(String path, Object payload, Class<T> responseType, ExecutionCall call) {
        URI origin;
        if (properties.isDiscoveryEnabled()) {
            ServiceInstance instance = loadBalancer == null ? null : loadBalancer.choose(properties.getServiceId());
            if (instance == null) {
                throw new IllegalStateException("No healthy execution instance available for " + properties.getServiceId());
            }
            origin = instance.getUri();
        } else {
            // Explicit direct mode supports the pre-gateway deployment; discovery never falls back to it.
            origin = URI.create(properties.getBaseUrl());
        }
        if (!("http".equals(origin.getScheme()) || "https".equals(origin.getScheme()))
                || origin.getHost() == null || origin.getUserInfo() != null || origin.getRawQuery() != null
                || origin.getFragment() != null || !(origin.getPath().isEmpty() || "/".equals(origin.getPath()))
                || properties.getToken().isBlank() || properties.getTimeoutMs() <= 0
                || properties.getToken().contains("\r") || properties.getToken().contains("\n")
                || properties.getMaxMessageBytes() < 1024 || properties.getMaxMessageBytes() > 128 * 1024 * 1024) {
            throw new IllegalStateException("Judge service configuration is invalid");
        }
        long started = System.nanoTime();
        long budget = TimeUnit.MILLISECONDS.toNanos(properties.getTimeoutMs());
        var remoteState = ExecutionRequestException.RemoteState.NOT_SENT;
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(origin.resolve(path))
                    .header(ServiceHeaders.REQUEST_ID, ServiceHeaders.currentRequestId())
                    .header(TOKEN_HEADER, properties.getToken())
                    .header("X-Judge-Protocol", properties.getProtocol()).header("Accept", "application/json");
            if (payload == null) {
                request.GET();
            } else {
                byte[] body = mapper.writeValueAsBytes(payload);
                if (body.length > properties.getMaxMessageBytes()) {
                    throw new IllegalStateException("Judge request exceeds the byte limit");
                }
                request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body));
            }
            long remaining = budget - (System.nanoTime() - started);
            if (remaining <= 0) throw new TimeoutException();
            request.timeout(Duration.ofNanos(remaining));
            // Execution requests are not retried: a lost response must not create unbounded duplicate work.
            remoteState = ExecutionRequestException.RemoteState.UNKNOWN;
            CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request.build(),
                    info -> new LimitedBody(properties.getMaxMessageBytes()));
            try {
                remaining = budget - (System.nanoTime() - started);
                if (remaining <= 0) throw new TimeoutException();
                HttpResponse<byte[]> response = pending.get(remaining, TimeUnit.NANOSECONDS);
                if (response.statusCode() != 200
                        || !properties.getProtocol().equals(response.headers().firstValue("X-Judge-Protocol").orElse(""))) {
                    if (call != null) throw requestFailure(ExecutionRequestException.Reason.REMOTE_FAILURE, remoteState, call);
                    throw new IllegalStateException("Judge service request failed (HTTP " + response.statusCode() + ")");
                }
                try (var parser = responseJsonFactory.createParser(ObjectReadContext.empty(), response.body())) {
                    JsonNode result = mapper.readTree(parser);
                    if (result == null || result.path("code").asInt() != 200 || !result.hasNonNull("data")) {
                        throw invalidResponse(call);
                    }
                    JsonNode data = result.get("data");
                    if (call != null && isV2()) {
                        if (!data.hasNonNull("call") || !call.equals(mapper.treeToValue(data.get("call"), ExecutionCall.class))
                                || !data.hasNonNull("result")) {
                            throw invalidResponse(call);
                        }
                        data = data.get("result");
                    }
                    requireEvidence(data, responseType, call);
                    T value = mapper.treeToValue(data, responseType);
                    if (parser.nextToken() != null) throw invalidResponse(call);
                    return value;
                }
            } finally {
                // This releases local HTTP resources only. The remote process may still be running.
                if (!pending.isDone()) pending.cancel(true);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (call != null) throw requestFailure(ExecutionRequestException.Reason.INTERRUPTED, remoteState, call);
            throw new IllegalStateException("Judge service request interrupted");
        } catch (TimeoutException ex) {
            if (call != null) throw requestFailure(ExecutionRequestException.Reason.DEADLINE_EXCEEDED, remoteState, call);
            throw new IllegalStateException("Judge service connection or response failed");
        } catch (ExecutionException ex) {
            if (call != null) throw requestFailure(ex.getCause() instanceof HttpTimeoutException
                    ? ExecutionRequestException.Reason.DEADLINE_EXCEEDED : ExecutionRequestException.Reason.CONNECTION_LOST, remoteState, call);
            throw new IllegalStateException("Judge service connection or response failed");
        } catch (JacksonException ex) {
            if (call != null) throw requestFailure(ExecutionRequestException.Reason.INVALID_RESPONSE, remoteState, call);
            throw new IllegalStateException("Judge service connection or response failed");
        }
    }

    private ExecutionRequestException requestFailure(ExecutionRequestException.Reason reason,
            ExecutionRequestException.RemoteState state, ExecutionCall call) {
        var attempt = call.attempt();
        log.warn("Execution request failed: task={}, round={}, attempt={}, execution={}, reason={}, remoteState={}",
                attempt.taskId(), attempt.round(), attempt.attemptId(), call.executionId(), reason, state);
        return new ExecutionRequestException(reason, state, call);
    }

    private IllegalStateException invalidResponse(ExecutionCall call) {
        return call == null ? new IllegalStateException("Invalid judge response envelope")
                : requestFailure(ExecutionRequestException.Reason.INVALID_RESPONSE, ExecutionRequestException.RemoteState.UNKNOWN, call);
    }

    private void requireEvidence(JsonNode data, Class<?> type, ExecutionCall call) {
        if (type == Compilation.class) {
            if (!data.path("success").isBoolean() || !data.path("diagnostics").isString() || !data.path("message").isString()) {
                throw invalidResponse(call);
            }
        } else if (type == RunResult.class) {
            for (String flag : List.of("timedOut", "memoryExceeded", "outputExceeded", "trustedMetrics")) {
                if (!data.path(flag).isBoolean()) throw invalidResponse(call);
            }
            if (!data.path("trustedMetrics").asBoolean() || !data.path("stdout").isString()
                    || !data.path("stderr").isString() || !data.path("metricsVersion").isString()
                    || data.path("metricsVersion").asText().isBlank()
                    || !data.path("exitCode").isIntegralNumber() || !data.path("exitCode").canConvertToInt()) {
                throw invalidResponse(call);
            }
            for (String metric : List.of("signal", "timeMs", "memoryKb", "timeUs", "cpuTimeUs", "wallTimeUs", "rawMemoryKb", "memoryBaselineKb")) {
                JsonNode value = data.path(metric);
                if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) throw invalidResponse(call);
            }
        }
    }

    /** Enforces the limit while bytes arrive, including responses without Content-Length. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private final int limit;
        private Flow.Subscription subscription;
        private long received;

        private LimitedBody(int limit) { this.limit = limit; }
        @Override public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) received += buffer.remaining();
            if (received > limit) {
                subscription.cancel();
                delegate.onError(new IOException("Judge response exceeds the byte limit"));
            } else {
                delegate.onNext(buffers);
            }
        }
        @Override public void onError(Throwable error) { delegate.onError(error); }
        @Override public void onComplete() { delegate.onComplete(); }
    }
}
