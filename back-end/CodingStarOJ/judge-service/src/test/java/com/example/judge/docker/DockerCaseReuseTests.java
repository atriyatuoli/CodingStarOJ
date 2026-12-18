package com.example.judge.docker;

import com.example.common.properties.JudgeProperties;
import com.example.judge.api.SandboxExecutionService.ExecutionAttempt;
import com.example.judge.api.SandboxExecutionService.ExecutionCall;
import com.example.judge.docker.DockerExecutionClient.ContainerSpec;
import com.example.judge.docker.DockerExecutionClient.Upload;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class DockerCaseReuseTests {
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final JudgeProperties properties = new JudgeProperties();
    private HttpServer engine;
    private DockerExecutionClient client;
    private volatile boolean capable = true;
    private volatile int supervisorExit;
    private int created;

    @BeforeEach
    void start() throws IOException {
        engine = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        engine.createContext("/", this::respond);
        engine.start();
        properties.getDocker().setHost("http://127.0.0.1:" + engine.getAddress().getPort());
        properties.getDocker().setAllowInsecure(true);
        client = new DockerExecutionClient(properties, new ObjectMapper());
    }

    @AfterEach
    void stop() {
        client.closeIdle();
        engine.stop(0);
    }

    @Test
    void uploadsProgramOnceButExecutesEveryInputAndDeletesOnShutdown() {
        run(1L, 1);
        run(1L, 1);
        assertThat(calls).filteredOn(s -> s.endsWith("/create")).hasSize(1);
        assertThat(calls).filteredOn(s -> s.endsWith("/archive")).hasSize(3);
        assertThat(calls).filteredOn(s -> s.endsWith("/exec")).hasSize(2);
        assertThat(calls).noneMatch(s -> s.startsWith("DELETE"));
        client.closeIdle();
        assertThat(calls).endsWith("DELETE /containers/c1");
    }

    @Test
    void changedProgramRoundAndDirtySupervisorPreventReuse() {
        run(1L, 1);
        run(1L, 2);
        supervisorExit = 200;
        run(2L, 2);
        assertThat(calls).endsWith("DELETE /containers/c3");
        run(2L, 2);
        assertThat(calls).endsWith("DELETE /containers/c4");
    }

    @Test
    void oldImageUnscopedTasksAndDisabledModeRemainDisposable() {
        capable = false;
        run(1L, 1);
        capable = true;
        run(null, 1);
        properties.getDocker().setReuseCases(false);
        run(1L, 1);
        assertThat(calls).filteredOn(s -> s.startsWith("DELETE")).hasSize(3);
    }

    private void run(Long round, int program) {
        var call = new ExecutionCall(new ExecutionAttempt("job", round, "attempt"), UUID.randomUUID().toString());
        client.execute(new ContainerSpec("case", "0:0", List.of("/usr/local/bin/codingstar-sandbox"),
                List.of(Upload.archive("/work", new byte[]{(byte) program}),
                        Upload.file("/work/input", new byte[]{1}, 0444)),
                64, Duration.ofSeconds(2), 1024, null, call));
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            calls.add(method + " " + path);
            exchange.getRequestBody().readAllBytes();
            int status = 200;
            String body = "";
            if (path.equals("/_ping")) body = "OK";
            else if (path.equals("/version")) body = "{\"ApiVersion\":\"1.45\"}";
            else if (path.startsWith("/images/")) body = """
                    {"Id":"image","Config":{"Labels":{"codingstaroj.case-reuse":"%s"}}}
                    """.formatted(capable ? "1" : "0");
            else if (path.equals("/containers/json")) body = "[]";
            else if (path.equals("/containers/create")) {
                status = 201;
                body = "{\"Id\":\"c" + (++created) + "\"}";
            } else if (path.endsWith("/exec")) {
                status = 201;
                body = "{\"Id\":\"exec1\"}";
            } else if (path.equals("/exec/exec1/json")) {
                body = "{\"Running\":false,\"ExitCode\":" + supervisorExit + "}";
            } else if (path.endsWith("/json")) body = "{\"State\":{\"Running\":true,\"OOMKilled\":false}}";
            else if (method.equals("DELETE") || path.startsWith("/containers/") && path.endsWith("/start")) status = 204;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
        }
    }
}
