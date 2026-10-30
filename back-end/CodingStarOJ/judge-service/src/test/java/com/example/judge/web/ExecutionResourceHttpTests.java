package com.example.judge.web;

import com.example.judge.JudgeApplication;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = JudgeApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.cloud.nacos.discovery.enabled=false", "judge-service.token=test-only-resource-token",
                "judge.docker.command-timeout-ms=500", "judge.docker.recovery-interval-ms=100",
                "judge.metrics.normalization-enabled=false", "runtime.enabled=true",
                "runtime.token=test-only-runtime-token-private", "runtime.instance-id=fixture-judge",
                "management.endpoints.web.exposure.include=health,codingstar,metrics,shutdown",
                "management.endpoint.shutdown.access=unrestricted"})
class ExecutionResourceHttpTests {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicReference<JsonNode> CREATED = new AtomicReference<>();
    private static final AtomicBoolean AVAILABLE = new AtomicBoolean(true);
    private static final HttpServer ENGINE = engine();
    private final HttpClient http = HttpClient.newHttpClient();
    @Value("${local.server.port}")
    private int port;

    @Test
    void localOperatorDiagnosticsUseTheirOwnCredentialAndCannotBeReachedThroughPathAliases() throws Exception {
        for (String path : new String[]{"/actuator/codingstar", "/actuator;alias=x/codingstar", "/actuator/metrics"}) {
            assertThat(get(path, true).statusCode()).isEqualTo(404);
        }
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/codingstar?identityOnly=true"))
                .header("X-Runtime-Token", "test-only-runtime-token-private").GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(MAPPER.readTree(response.body()).path("instance").asText()).isEqualTo("fixture-judge");
        assertThat(response.body()).doesNotContain("test-only-runtime-token-private", "test-only-resource-token");
        var shutdown = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/shutdown"))
                .header("X-Runtime-Token", "test-only-runtime-token-private").header("X-Runtime-Instance", "stale-instance")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        assertThat(http.send(shutdown, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(409);
        assertThat(get("/actuator/health/liveness", false).statusCode()).isEqualTo(200);
    }

    @Test
    void protectedDiagnosticsAndReadinessRecoverAutomaticallyAfterDockerOutage() throws Exception {
        assertThat(get("/internal/v2/resources", false).statusCode()).isEqualTo(401);
        assertThat(get("/internal/v2/resources", true).statusCode()).isEqualTo(200);
        try {
            AVAILABLE.set(false);
            assertThat(get("/internal/v2/health", true).statusCode()).isEqualTo(503);
            assertThat(get("/actuator/health/readiness", false).statusCode()).isEqualTo(503);
            assertThat(get("/actuator/health/liveness", false).statusCode()).isEqualTo(200);
            assertThat(MAPPER.readTree(get("/internal/v2/resources", true).body())
                    .path("data").path("state").asText()).isEqualTo("DOCKER_UNAVAILABLE");
        } finally {
            AVAILABLE.set(true);
        }
        await().atMost(Duration.ofSeconds(4)).untilAsserted(() ->
                assertThat(MAPPER.readTree(get("/internal/v2/resources", true).body())
                        .path("data").path("state").asText()).isEqualTo("READY"));
        assertThat(get("/actuator/health/readiness", false).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> get(String path, boolean authenticated) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(3));
        if (authenticated) request.header("X-Judge-Token", "test-only-resource-token")
                .header("X-Judge-Protocol", "execution-v2");
        return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @DynamicPropertySource
    static void docker(DynamicPropertyRegistry properties) {
        properties.add("judge.docker.host", () -> "http://127.0.0.1:" + ENGINE.getAddress().getPort());
    }

    @AfterAll
    static void stopEngine() {
        ENGINE.stop(0);
    }

    @Test
    void v2CreateLossRetainsExactBusinessAttemptOnTheDockerResource() throws Exception {
        String request = """
                {"call":{"attempt":{"taskId":"task-71","round":3,"attemptId":"12"},
                "executionId":"fedcad84-647f-49ea-ae48-c5dc069477e4"},
                "language":"CPP17","sourceCode":"int main(){}"}
                """;
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/internal/v2/compilations"))
                .timeout(Duration.ofSeconds(5)).header("X-Judge-Token", "test-only-resource-token")
                .header("X-Judge-Protocol", "execution-v2").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request)).build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(503);
        JsonNode labels = CREATED.get().path("Labels");
        assertThat(labels.path("codingstaroj.task").asText()).isEqualTo("task-71");
        assertThat(labels.path("codingstaroj.round").asText()).isEqualTo("3");
        assertThat(labels.path("codingstaroj.attempt").asText()).isEqualTo("12");
        assertThat(labels.path("codingstaroj.execution").asText()).isEqualTo("fedcad84-647f-49ea-ae48-c5dc069477e4");
    }

    private static HttpServer engine() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try {
                    String path = exchange.getRequestURI().getPath();
                    if (!AVAILABLE.get()) {
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    if (path.equals("/containers/create")) {
                        CREATED.set(MAPPER.readTree(exchange.getRequestBody().readAllBytes()));
                        return;
                    }
                    String body = switch (path) {
                        case "/_ping" -> "OK";
                        case "/version" -> "{\"ApiVersion\":\"1.45\"}";
                        case "/containers/json" -> "[]";
                        default -> "{\"Id\":\"sha256:runner\"}";
                    };
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } finally {
                    exchange.close();
                }
            });
            server.start();
            return server;
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
