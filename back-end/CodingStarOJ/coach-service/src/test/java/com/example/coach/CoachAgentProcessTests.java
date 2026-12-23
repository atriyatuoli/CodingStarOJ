package com.example.coach;

import com.example.coach.client.CoachHttpClient;
import com.example.coach.client.CoachRemote;
import com.example.coach.config.CoachSettings;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Exercises the Java-to-Python protocol with a real graph and a loopback-only model fixture. */
@EnabledIfEnvironmentVariable(named = "COACH_TEST_PYTHON", matches = ".+")
class CoachAgentProcessTests {
    @Test
    void pythonGraphAcceptsTheJavaEnvelopeAndReturnsACandidateForStudentConfirmation() throws Exception {
        var calls = new AtomicInteger();
        var provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var mapper = new ObjectMapper();
        provider.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            calls.incrementAndGet();
            var choice = java.util.Map.of("focus", "initialization", "line", 1, "candidateInput", "-3");
            var message = java.util.Map.of("content", mapper.writeValueAsString(choice));
            byte[] body = mapper.writeValueAsBytes(java.util.Map.of("choices", java.util.List.of(java.util.Map.of("message", message))));
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        provider.start();
        try {
            var launcher = new ProcessBuilder(System.getenv("COACH_TEST_PYTHON"), "-B", "-u", "-c", """
                    from codingstar_agent.config import Settings
                    from codingstar_agent.server import AgentServer
                    with AgentServer(('127.0.0.1', 0), Settings.from_env()) as server:
                        print(server.server_port, flush=True)
                        server.serve_forever()
                    """);
            launcher.directory(Path.of("..", "..", "..", "agent").toAbsolutePath().normalize().toFile());
            var env = launcher.environment();
            String token = UUID.randomUUID().toString();
            env.put("AGENT_API_TOKEN", token);
            env.put("AGENT_COACH_LOCAL_FREE", "true");
            env.put("LLM_BASE_URL", "http://127.0.0.1:" + provider.getAddress().getPort() + "/v1");
            env.put("LLM_API_KEY", "fixture");
            env.put("LLM_MODEL", "fixture");
            env.put("NO_PROXY", "127.0.0.1,localhost");
            env.put("NACOS_ENABLED", "false");
            env.put("LLM_QUOTA_REDIS_URL", "");
            env.put("RAG_ENABLED", "false");
            launcher.redirectError(ProcessBuilder.Redirect.INHERIT);
            Process agent = launcher.start();
            try {
                String port = CompletableFuture.supplyAsync(agent.inputReader(StandardCharsets.UTF_8).lines()::findFirst)
                        .get(40, TimeUnit.SECONDS).orElseThrow();
                var settings = new CoachSettings();
                settings.setAgentUrl("http://127.0.0.1:" + Integer.parseInt(port));
                settings.setAgentToken(token);
                var client = new CoachHttpClient(settings, mapper, null);
                var result = client.step(UUID.randomUUID().toString(),
                        new CoachRemote.Step("EXAMPLE", "输出非空数组的最大值", "best = 0", "PYTHON3", null, null, null, null));
                assertThat(result.candidateInput()).isEqualTo("-3");
                assertThat(result.message()).isNotBlank();
                assertThat(calls.get()).isEqualTo(1);
            } finally {
                agent.destroyForcibly();
                agent.waitFor(10, TimeUnit.SECONDS);
            }
        } finally { provider.stop(0); }
    }
}
