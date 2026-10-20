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

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Core-side adapter. Docker and its control-plane credentials are absent from this application. */
@Component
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
        JsonNode health = exchange("/internal/v1/health", null, JsonNode.class);
        if (!"READY".equals(health.path("status").asText())) {
            throw new IllegalStateException("Judge service is not ready");
        }
    }

    @Override
    public Compilation compile(String owner, Language language, String sourceCode) {
        Compilation result = exchange("/internal/v1/compilations", new CompileRequest(owner, language, sourceCode), Compilation.class);
        if (result.success() && (result.program() == null || result.program().language() != language)) {
            throw new IllegalStateException("Invalid judge compilation response");
        }
        return result;
    }

    @Override
    public RunResult run(String owner, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        return exchange("/internal/v1/runs", new RunRequest(owner, program, input, timeLimitMs, memoryLimitMb), RunResult.class);
    }

    private <T> T exchange(String path, Object payload, Class<T> responseType) {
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
                || properties.getMaxMessageBytes() < 1024 || properties.getMaxMessageBytes() > 128 * 1024 * 1024) {
            throw new IllegalStateException("Judge service configuration is invalid");
        }
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(origin.resolve(path))
                    .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header(ServiceHeaders.REQUEST_ID, ServiceHeaders.currentRequestId())
                    .header(TOKEN_HEADER, properties.getToken())
                    .header("X-Judge-Protocol", VERSION).header("Accept", "application/json");
            if (payload == null) {
                request.GET();
            } else {
                byte[] body = mapper.writeValueAsBytes(payload);
                if (body.length > properties.getMaxMessageBytes()) {
                    throw new IllegalStateException("Judge request exceeds the byte limit");
                }
                request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body));
            }
            // Execution requests are not retried: a lost response must not create unbounded duplicate work.
            CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request.build(),
                    info -> new LimitedBody(properties.getMaxMessageBytes()));
            try {
                HttpResponse<byte[]> response = pending.get(properties.getTimeoutMs(), TimeUnit.MILLISECONDS);
                if (response.statusCode() != 200
                        || !VERSION.equals(response.headers().firstValue("X-Judge-Protocol").orElse(""))) {
                    throw new IllegalStateException("Judge service request failed (HTTP " + response.statusCode() + ")");
                }
                try (var parser = responseJsonFactory.createParser(ObjectReadContext.empty(), response.body())) {
                    JsonNode result = mapper.readTree(parser);
                    if (result == null || result.path("code").asInt() != 200 || !result.hasNonNull("data")) {
                        throw new IllegalStateException("Invalid judge response envelope");
                    }
                    return mapper.treeToValue(result.get("data"), responseType);
                }
            } finally {
                if (!pending.isDone()) pending.cancel(true);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Judge service request interrupted");
        } catch (JacksonException | ExecutionException | TimeoutException ex) {
            throw new IllegalStateException("Judge service connection or response failed");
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
