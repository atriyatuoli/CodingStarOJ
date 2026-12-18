package com.example.clients.judge;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
        properties.setProtocol(SandboxExecutionService.VERSION);
        client = new JudgeServiceClient(properties, mapper);
    }

    @AfterEach
    void cleanup() {
        server.stop(0);
        pool.shutdownNow();
    }

    @Test
    void labelsCoachExecutionUsingTheInternalAttemptIdentity() {
        var headers = new java.util.concurrent.ConcurrentHashMap<String, String>();
        server.createContext("/internal/v1/compilations", exchange -> {
            var call = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.CompileRequest.class);
            headers.put(call.owner(), java.util.Objects.toString(exchange.getRequestHeaders().getFirst("X-Judge-Workload"), ""));
            reply(exchange, Result.success(new SandboxExecutionService.Compilation(false, null, "", "Compile error")));
        });
        client.compile("coach-12", Language.CPP17, "source");
        client.compile("submission-12", Language.CPP17, "source");
        assertThat(headers).containsEntry("coach-12", "coach").containsEntry("submission-12", "");
    }

    @ParameterizedTest
    @ValueSource(strings = {"execution-v1", "execution-v2"})
    void marksSelfRunCompilationAndExecutionAcrossProtocols(String protocol) {
        properties.setProtocol(protocol);
        var workloads = new java.util.concurrent.CopyOnWriteArrayList<String>();
        server.createContext("/", exchange -> {
            workloads.add(java.util.Objects.toString(exchange.getRequestHeaders().getFirst("X-Judge-Workload"), ""));
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("X-Judge-Protocol", protocol);
            exchange.sendResponseHeaders(429, -1);
            exchange.close();
        });
        var attempt = SandboxExecutionService.ExecutionAttempt.verification("selfrun-12");
        var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work");
        var compileFailure = catchThrowableOfType(() -> client.compile(attempt, Language.CPP17, "source"),
                ExecutionRequestException.class);
        var runFailure = catchThrowableOfType(() -> client.run(attempt, program, "", 1000, 256),
                ExecutionRequestException.class);
        assertThat(workloads).containsExactly("self-run", "self-run");
        assertThat(compileFailure.getReason().name()).isEqualTo("CAPACITY_EXHAUSTED");
        assertThat(runFailure.getReason()).isEqualTo(compileFailure.getReason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"selfrun-12", "submission-12"})
    void containerLimitEvidenceWithoutMeasurementsIsAcceptedOnlyForSelfRun(String taskId) {
        properties.setProtocol(SandboxExecutionService.CURRENT_VERSION);
        var attempt = SandboxExecutionService.ExecutionAttempt.verification(taskId);
        var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work");
        server.createContext("/internal/v2/runs", exchange -> {
            var request = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.RunRequestV2.class);
            replyV2(exchange, request.call(), new SandboxExecutionService.RunResult(
                    false, true, false, 137, 0, -1, -1, "", "", false, -1, -1, -1, -1, -1, "container-limit-v1"));
        });
        if (taskId.startsWith("selfrun-")) {
            assertThat(client.run(attempt, program, "", 1000, 256).memoryExceeded()).isTrue();
        } else {
            assertThatThrownBy(() -> client.run(attempt, program, "", 1000, 256))
                    .isInstanceOf(ExecutionRequestException.class);
        }
    }

    @Test
    void deadlineAlsoBoundsABlockedRequestUpload() throws Exception {
        properties.setProtocol(SandboxExecutionService.CURRENT_VERSION);
        properties.setTimeoutMs(1000);
        var release = new java.util.concurrent.CountDownLatch(1);
        var received = new java.util.concurrent.CountDownLatch(1);
        try (var listener = new java.net.ServerSocket()) {
            listener.setReceiveBufferSize(1024);
            listener.bind(new InetSocketAddress("127.0.0.1", 0));
            properties.setBaseUrl("http://127.0.0.1:" + listener.getLocalPort());
            var receiver = pool.submit(() -> {
                try (var socket = listener.accept()) {
                    socket.getInputStream().readNBytes(128);
                    received.countDown();
                    release.await();
                } catch (IOException | InterruptedException ex) { throw new RuntimeException(ex); }
            });
            long started = System.nanoTime();
            try {
                var failure = catchThrowableOfType(() -> client.compile("upload-verification", Language.CPP17, "x".repeat(4 * 1024 * 1024)), ExecutionRequestException.class);
                assertThat(failure).isNotNull();
                assertThat(failure.getReason()).isEqualTo(ExecutionRequestException.Reason.DEADLINE_EXCEEDED);
                assertThat(failure.getRemoteState()).isEqualTo(ExecutionRequestException.RemoteState.UNKNOWN);
                assertThat(received.getCount()).isZero();
                assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(3000);
            } finally { release.countDown(); }
            receiver.get(2, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"noHeaders", "lostResponse"})
    void boundsMissingHeadersAndDoesNotReplayAPostWhoseResponseWasLost(String fault) {
        properties.setProtocol(SandboxExecutionService.CURRENT_VERSION);
        properties.setTimeoutMs(300);
        var requests = new AtomicInteger();
        var release = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/internal/v2/compilations", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if (fault.equals("noHeaders")) {
                try { release.await(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            }
            exchange.close();
        });
        try {
            var failure = catchThrowableOfType(() -> client.compile("verification", Language.CPP17, "int main(){}"), ExecutionRequestException.class);
            assertThat(failure).isNotNull();
            assertThat(failure.getRemoteState()).isEqualTo(ExecutionRequestException.RemoteState.UNKNOWN);
            assertThat(failure.getReason()).isEqualTo(fault.equals("noHeaders")
                    ? ExecutionRequestException.Reason.DEADLINE_EXCEEDED : ExecutionRequestException.Reason.CONNECTION_LOST);
            assertThat(requests.get()).isEqualTo(1);
        } finally { release.countDown(); }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"C17, /work", "C17, /", "PYTHON3, /work", "PYTHON3, /"})
    void verifiesSingleFileArtifactDestination(Language language, String destination) {
        properties.setProtocol(SandboxExecutionService.CURRENT_VERSION);
        server.createContext("/internal/v2/compilations", exchange -> {
            var request = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.CompileRequestV2.class);
            var program = new SandboxExecutionService.CompiledProgram(request.language(), new byte[]{1}, destination);
            replyV2(exchange, request.call(), new SandboxExecutionService.Compilation(true, program, "", ""));
        });
        if (destination.equals("/work")) {
            assertThat(client.compile("verification", language, "source").success()).isTrue();
        } else {
            assertThatThrownBy(() -> client.compile("verification", language, "source"))
                    .isInstanceOf(ExecutionRequestException.class);
        }
    }

    @Test
    void rejectsAnEmptySuccessfulCompilationArtifact() {
        properties.setProtocol(SandboxExecutionService.CURRENT_VERSION);
        server.createContext("/internal/v2/compilations", exchange -> {
            var request = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.CompileRequestV2.class);
            var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[0], "/work");
            replyV2(exchange, request.call(), new SandboxExecutionService.Compilation(true, program, "", ""));
        });
        assertThatThrownBy(() -> client.compile("verification", Language.CPP17, "int main(){}"))
                .isInstanceOf(ExecutionRequestException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrongAttempt", "missingMetrics", "untrustedMetrics", "missingStdout", "negativeMetrics"})
    void rejectsUncorrelatedOrIncompleteExecutionEvidence(String fault) {
        properties.setProtocol(SandboxExecutionService.CURRENT_VERSION);
        var attempt = new SandboxExecutionService.ExecutionAttempt("task-71", 3L, "12");
        server.createContext("/internal/v2/runs", exchange -> {
            var request = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.RunRequestV2.class);
            var result = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(
                    new SandboxExecutionService.RunResult(false, false, false, 0, 0, 1, 1, "42\n", "", true));
            var call = request.call();
            switch (fault) {
                case "wrongAttempt" -> call = new SandboxExecutionService.ExecutionCall(
                        new SandboxExecutionService.ExecutionAttempt("task-71", 2L, "11"), call.executionId());
                case "missingMetrics" -> result.remove("wallTimeUs");
                case "untrustedMetrics" -> result.put("trustedMetrics", false);
                case "missingStdout" -> result.remove("stdout");
                case "negativeMetrics" -> result.put("cpuTimeUs", -1);
                default -> throw new AssertionError(fault);
            }
            replyV2(exchange, call, result);
        });
        var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work");
        var failure = catchThrowableOfType(() -> client.run(attempt, program, "", 1000, 256), ExecutionRequestException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getReason()).isEqualTo(ExecutionRequestException.Reason.INVALID_RESPONSE);
        assertThat(failure.getRemoteState()).isEqualTo(ExecutionRequestException.RemoteState.UNKNOWN);
    }

    @Test
    void timedOutPostReportsUnknownRemoteStateWithoutRetryingOrClaimingTermination() throws Exception {
        properties.setProtocol(SandboxExecutionService.CURRENT_VERSION);
        properties.setTimeoutMs(300);
        var attempt = SandboxExecutionService.ExecutionAttempt.verification("ai-generation-15");
        var requests = new AtomicInteger();
        var release = new java.util.concurrent.CountDownLatch(1);
        var remoteContinued = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/internal/v2/compilations", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("X-Judge-Protocol", "execution-v2");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write(' '); out.flush();
                try { release.await(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                remoteContinued.countDown();
            }
        });
        long started = System.nanoTime();
        try {
            var failure = catchThrowableOfType(() -> client.compile(attempt, Language.CPP17, "private source"), ExecutionRequestException.class);
            assertThat(failure).isNotNull();
            assertThat(failure.getReason()).isEqualTo(ExecutionRequestException.Reason.DEADLINE_EXCEEDED);
            assertThat(failure.getRemoteState()).isEqualTo(ExecutionRequestException.RemoteState.UNKNOWN);
            assertThat(failure.getCall().attempt()).isEqualTo(attempt);
            assertThat(failure.getMessage()).doesNotContain("private source", properties.getToken());
            assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(2000);
            assertThat(requests.get()).isEqualTo(1);
            assertThat(remoteContinued.getCount()).isEqualTo(1);
        } finally { release.countDown(); }
        assertThat(remoteContinued.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void correlatesCompilationAndRunsWithOneBusinessAttemptAndDistinctCalls() throws Exception {
        properties.setProtocol(SandboxExecutionService.CURRENT_VERSION);
        var attempt = new SandboxExecutionService.ExecutionAttempt("task-71", 3L, "12");
        var calls = new java.util.ArrayList<SandboxExecutionService.ExecutionCall>();
        var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work");
        server.createContext("/internal/v2/compilations", exchange -> {
            var request = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.CompileRequestV2.class);
            assertThat(request.call().attempt()).isEqualTo(attempt);
            calls.add(request.call());
            replyV2(exchange, request.call(), new SandboxExecutionService.Compilation(true, program, "", ""));
        });
        server.createContext("/internal/v2/runs", exchange -> {
            var request = mapper.readValue(exchange.getRequestBody(), SandboxExecutionService.RunRequestV2.class);
            assertThat(request.call().attempt()).isEqualTo(attempt);
            calls.add(request.call());
            replyV2(exchange, request.call(), new SandboxExecutionService.RunResult(false, false, false, 0, 0, 1, 1, "42\n", "", true));
        });
        var compiled = client.compile(attempt, Language.CPP17, "int main(){}");
        assertThat(client.run(attempt, compiled.program(), "", 1000, 256).stdout()).isEqualTo("42\n");
        assertThat(calls).hasSize(2);
        assertThat(calls.get(0).executionId()).isNotEqualTo(calls.get(1).executionId());
    }

    private void replyV2(HttpExchange exchange, SandboxExecutionService.ExecutionCall call, Object result) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(Result.success(new SandboxExecutionService.ExecutionResponse<>(call, result)));
        exchange.getResponseHeaders().add("X-Judge-Protocol", SandboxExecutionService.CURRENT_VERSION);
        exchange.sendResponseHeaders(200, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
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
