package com.example.server.judge;

import com.example.common.properties.JudgeServiceProperties;
import com.example.common.result.Result;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

class JudgeServiceClientTests {
    private final ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
    private final JudgeServiceProperties properties = new JudgeServiceProperties();
    private HttpServer server;
    private java.util.concurrent.ExecutorService pool;
    private JudgeServiceClient client;

    @BeforeEach
    void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pool = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(pool);
        server.start();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setToken("test-only-judge-token-never-a-real-secret");
        client = new JudgeServiceClient(properties, mapper);
    }

    @AfterEach
    void cleanup() {
        server.stop(0);
        pool.shutdownNow();
    }

    @Test
    void preservesTypedCompileAndRunResultsAcrossHttp() throws Exception {
        var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1, 2, 3}, "/work");
        server.createContext("/internal/v1/compilations", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst(SandboxExecutionService.TOKEN_HEADER)).isEqualTo(properties.getToken());
            var request = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.CompileRequest.class);
            assertThat(request.sourceCode()).isEqualTo("int main(){}\n");
            reply(exchange, Result.success(new SandboxExecutionService.Compilation(true, program, "", "")));
        });
        var expected = new SandboxExecutionService.RunResult(false, false, false, 0, 0, 5, 2048, "3\n", "", true);
        server.createContext("/internal/v1/runs", exchange -> {
            var request = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.RunRequest.class);
            assertThat(request.program().artifact()).containsExactly(1, 2, 3);
            assertThat(request.input()).isEqualTo("1 2\n");
            reply(exchange, Result.success(expected));
        });
        var compiled = client.compile("submission-1", Language.CPP17, "int main(){}\n");
        assertThat(compiled.success()).isTrue();
        assertThat(client.run("submission-1", compiled.program(), "1 2\n", 1000, 256)).isEqualTo(expected);
    }

    @Test
    void refusesMissingTokenAndCredentialBearingOriginsBeforeSending() {
        properties.setToken("");
        assertThatThrownBy(client::requireReady).hasMessage("Judge service configuration is invalid");
        properties.setToken("test-token");
        properties.setBaseUrl("http://user:password@127.0.0.1:8081");
        assertThatThrownBy(client::requireReady).hasMessage("Judge service configuration is invalid");
    }

    @Test
    void doesNotRedirectOrExposeErrorBodies() {
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.getResponseHeaders().add("Location", properties.getBaseUrl() + "/redirected");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        assertThatThrownBy(client::requireReady).hasMessageContaining("HTTP 302");
        assertThat(requests.get()).isEqualTo(1);
    }

    @Test
    void boundsResponsesWithoutAContentLength() {
        properties.setMaxMessageBytes(1024);
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("X-Judge-Protocol", SandboxExecutionService.VERSION);
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) { out.write(new byte[4096]); }
        });
        assertThatThrownBy(client::requireReady).hasMessage("Judge service connection or response failed");
    }

    @Test
    void deadlineIncludesAStalledResponseBody() {
        properties.setTimeoutMs(100);
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("X-Judge-Protocol", SandboxExecutionService.VERSION);
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write(' ');
                out.flush();
                try { Thread.sleep(3000); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            }
        });
        long started = System.nanoTime();
        assertThatThrownBy(client::requireReady).hasMessage("Judge service connection or response failed");
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(2000);
    }

    @Test
    void sanitizesInternalFailures() {
        server.createContext("/", exchange -> {
            byte[] secret = "private Docker endpoint or token".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, secret.length);
            try (var out = exchange.getResponseBody()) { out.write(secret); }
        });
        assertThatThrownBy(client::requireReady).hasMessage("Judge service request failed (HTTP 503)");
    }

    @Test
    void rejectsSuccessfulResponsesFromAnIncompatibleProtocol() {
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("X-Judge-Protocol", "execution-v0");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        assertThatThrownBy(client::requireReady).hasMessage("Judge service request failed (HTTP 200)");
    }

    @Test
    void acceptsBinaryArtifactsAboveTheDefaultJacksonStringLimit() throws Exception {
        byte[] artifact = new byte[16 * 1024 * 1024];
        artifact[artifact.length - 1] = 42;
        var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, artifact, "/work");
        server.createContext("/internal/v1/compilations", exchange ->
                reply(exchange, Result.success(new SandboxExecutionService.Compilation(true, program, "", ""))));
        var result = client.compile("submission-large", Language.CPP17, "int main(){}");
        assertThat(result.program().artifact()).containsExactly(artifact);
    }

    private void reply(HttpExchange exchange, Object value) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(value);
        exchange.getResponseHeaders().add("X-Judge-Protocol", SandboxExecutionService.VERSION);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
    }
}
