package com.example.judge.gojudge;

import com.example.common.properties.JudgeServiceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "judge.engine", havingValue = "go-judge")
final class GoJudgeClient {
    private static final Logger log = LoggerFactory.getLogger(GoJudgeClient.class);
    private static final Duration CONTROL = Duration.ofSeconds(5);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(CONTROL)
            .version(HttpClient.Version.HTTP_1_1).build();
    private final URI endpoint;
    private final String token;
    private final ObjectMapper mapper;
    private final int maxResponse;

    GoJudgeClient(@Value("${judge.go-judge.endpoint}") URI endpoint,
                  @Value("${judge.go-judge.token:}") String token,
                  ObjectMapper mapper, JudgeServiceProperties service) {
        boolean local = Set.of("127.0.0.1", "localhost", "[::1]").contains(String.valueOf(endpoint.getHost()));
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null
                || endpoint.getFragment() != null || !Set.of("", "/").contains(endpoint.getPath())
                || !("https".equals(endpoint.getScheme()) || local && "http".equals(endpoint.getScheme()))
                || (!local && token.isBlank())) {
            throw new IllegalStateException("Use loopback or an authenticated HTTPS go-judge origin");
        }
        this.endpoint = endpoint;
        this.token = token;
        this.mapper = mapper;
        this.maxResponse = service.getMaxMessageBytes();
    }

    void checkConfig() {
        JsonNode config = mapper.readTree(exchange(request("/config").GET(), CONTROL, 65536));
        var runner = config.path("runnerConfig");
        int version = runner.path("cgroupType").asInt(0);
        var controllers = runner.path("cgroupControllers").valueStream().map(JsonNode::asText).toList();
        if (!config.path("copyOutOptional").asBoolean(false) || (version != 1 && version != 2)
                || !controllers.containsAll(List.of("memory", "pids", version == 1 ? "cpuacct" : "cpu"))) {
            throw new IllegalStateException("go-judge requires cgroups and optional copy-out");
        }
    }

    JsonNode execute(Map<String, Object> command, long wallNs) {
        var body = mapper.writeValueAsBytes(Map.of("cmd", List.of(command)));
        var post = request("/run").header("Content-Type", "application/json").POST(BodyPublishers.ofByteArray(body));
        JsonNode array = mapper.readTree(exchange(post, Duration.ofNanos(wallNs).plusSeconds(5), maxResponse));
        if (!array.isArray() || array.size() != 1 || !array.get(0).isObject()) {
            throw new IllegalStateException("Invalid go-judge result count");
        }
        return array.get(0);
    }

    String upload(byte[] bytes) {
        String boundary = UUID.randomUUID().toString();
        var body = BodyPublishers.concat(
                BodyPublishers.ofString("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; "
                        + "filename=\"program\"\r\nContent-Type: application/octet-stream\r\n\r\n"),
                BodyPublishers.ofByteArray(bytes), BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var post = request("/file").header("Content-Type", "multipart/form-data; boundary=" + boundary).POST(body);
        return fileId(mapper.readTree(exchange(post, CONTROL, 1024)));
    }

    static String fileId(JsonNode id) {
        if (!id.isString() || !id.asText().matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalStateException("Invalid go-judge file identifier");
        }
        return id.asText();
    }

    byte[] download(String id, int limit) {
        return exchange(request("/file/" + id).GET(), CONTROL, limit);
    }

    void release(String id) {
        try {
            exchange(request("/file/" + id).DELETE(), CONTROL, 1024);
        } catch (RuntimeException ex) {
            log.warn("go-judge file cleanup failed, server expiry required");
        }
    }

    private HttpRequest.Builder request(String path) {
        var builder = HttpRequest.newBuilder(endpoint.resolve(path));
        if (!token.isBlank()) builder.header("Authorization", "Bearer " + token);
        return builder;
    }

    // The JDK input-stream handler completes on headers. Bound both the body and its read deadline.
    private byte[] exchange(HttpRequest.Builder request, Duration timeout, int limit) {
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            var response = http.send(request.timeout(timeout).build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) throw new IllegalStateException("go-judge HTTP " + response.statusCode());
                CompletableFuture<byte[]> read = new CompletableFuture<>();
                Thread.startVirtualThread(() -> {
                    try {
                        read.complete(body.readNBytes(limit + 1));
                    } catch (IOException ex) {
                        read.completeExceptionally(ex);
                    }
                });
                byte[] bytes = read.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (bytes.length > limit) throw new IllegalStateException("Oversized go-judge response");
                return bytes;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("go-judge request interrupted", ex);
        } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ex) {
            throw new IllegalStateException("go-judge unavailable", ex);
        }
    }
}
