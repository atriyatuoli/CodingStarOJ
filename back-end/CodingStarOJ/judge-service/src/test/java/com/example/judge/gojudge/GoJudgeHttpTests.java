package com.example.judge.gojudge;

import com.example.judge.JudgeApplication;
import com.example.judge.api.SandboxExecutionService;
import com.example.judge.docker.DockerExecutionClient;
import com.example.judge.docker.DockerResourceRecovery;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = JudgeApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"judge.engine=go-judge", "judge-service.token=fixture-service", "judge.go-judge.token=fixture-backend",
                "spring.cloud.nacos.discovery.enabled=false", "judge.docker.host=invalid"})
class GoJudgeHttpTests {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> EVENTS = new CopyOnWriteArrayList<>();
    private static HttpServer backend;
    @Autowired ApplicationContext context;
    @Value("${local.server.port}") int port;
    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws IOException {
        backend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        backend.createContext("/", GoJudgeHttpTests::respond);
        backend.start();
        registry.add("judge.go-judge.endpoint", () -> "http://127.0.0.1:" + backend.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        backend.stop(0);
    }

    @Test
    void switchesEngineAndPreservesBothProtocols() throws Exception {
        assertThat(context.getBeansOfType(DockerExecutionClient.class)).isEmpty();
        assertThat(context.getBeansOfType(DockerResourceRecovery.class)).isEmpty();
        assertThat(context.getBean(SandboxExecutionService.class)).isInstanceOf(GoJudgeExecutionService.class);
        assertThat(http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/actuator/health/readiness")).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        var compile = call("one");
        var compiled = post("v2", "compilations", Map.of("call", compile, "language", "CPP17", "sourceCode", "code"), 200);
        assertThat(compiled.path("call").path("executionId").asText()).isEqualTo(compile.get("executionId"));
        var program = compiled.at("/result/program");
        assertThat(program.path("artifact").binaryValue()).containsExactly(0, 1, -1);
        var run = post("v2", "runs", run(program, "one"), 200);
        assertThat(run.at("/result/stdout").asText()).isEqualTo("42");
        assertThat(run.at("/result/metricsVersion").asText()).isEqualTo("go-judge-cgroup-v1");
        post("v2", "runs", run(program, "two"), 200);
        post("v1", "runs", Map.of("owner", "legacy", "program", program, "input", "error",
                "timeLimitMs", 1000, "memoryLimitMb", 256), 503);
        context.getBean(GoJudgeArtifacts.class).close();
        assertThat(EVENTS).containsSubsequence("GET /file/compiled", "run compiled", "POST /file",
                "run uploaded", "POST /file", "run uploaded", "DELETE /file/uploaded");
        assertThat(EVENTS).contains("DELETE /file/compiled");
    }

    private Map<String, Object> run(JsonNode program, String attempt) {
        return Map.of("call", call(attempt), "program", program, "input", "41", "timeLimitMs", 1000, "memoryLimitMb", 256);
    }

    private Map<String, Object> call(String attempt) {
        return Map.of("executionId", UUID.randomUUID().toString(),
                "attempt", Map.of("taskId", "trial", "round", 1, "attemptId", attempt));
    }

    private JsonNode post(String version, String path, Object body, int expected) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/" + version + "/" + path))
                .header("Content-Type", "application/json").header("X-Judge-Token", "fixture-service")
                .header("X-Judge-Protocol", "execution-" + version)
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))).build();
        var response = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(expected);
        return JSON.readTree(response.body()).path("data");
    }

    private static void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"Bearer fixture-backend".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            String path = exchange.getRequestURI().getPath();
            EVENTS.add(exchange.getRequestMethod() + " " + path);
            byte[] request = exchange.getRequestBody().readAllBytes();
            byte[] bytes = switch (path) {
                case "/config" -> JSON.writeValueAsBytes(Map.of("copyOutOptional", true,
                        "runnerConfig", Map.of("cgroupType", 2, "cgroupControllers", List.of("cpu", "memory", "pids"))));
                case "/file" -> JSON.writeValueAsBytes("uploaded");
                case "/run" -> execute(JSON.readTree(request).at("/cmd/0"));
                default -> exchange.getRequestMethod().equals("DELETE") ? new byte[0] : new byte[]{0, 1, -1};
            };
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static byte[] execute(JsonNode cmd) {
        var result = JSON.createObjectNode().put("status", "Accepted").put("exitStatus", 0)
                .put("time", 1200).put("runTime", 2300).put("memory", 2048);
        result.putObject("files").put("stdout", "42").put("stderr", "");
        if (cmd.has("copyOutCached")) result.putObject("fileIds").put("main", "compiled");
        if (cmd.at("/copyIn/main/fileId").isString()) EVENTS.add("run " + cmd.at("/copyIn/main/fileId").asText());
        if ("error".equals(cmd.at("/files/0/content").asText())) result.put("status", "Internal Error");
        return JSON.writeValueAsBytes(List.of(result));
    }
}
