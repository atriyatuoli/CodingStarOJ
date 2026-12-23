package com.example.coach;

import com.example.common.exception.BusinessException;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.enums.UserRole;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** Exercises the Java-to-Python protocol with a real graph and a loopback-only model fixture. */
@EnabledIfEnvironmentVariable(named = "COACH_TEST_PYTHON", matches = ".+")
class CoachAgentProcessTests {
    @TempDir Path ledgerDirectory;
    private record Choice(String focus, int line, String candidateInput) {}

    @Test
    void pythonGraphAcceptsTheJavaEnvelopeAndReturnsACandidateForStudentConfirmation() throws Exception {
        withAgent(n -> new Choice("initialization", 1, "-3"), (client, calls) -> {
            var task = UUID.randomUUID().toString();
            var step = new CoachRemote.Step("EXAMPLE", "输出非空数组的最大值", "best = 0", "PYTHON3", null, null, null, null);
            var result = client.step(task, step);
            assertThat(result.candidateInput()).isEqualTo("-3");
            assertThat(result.message()).isNotBlank();
            assertThatThrownBy(() -> client.step(task, step)).isInstanceOf(BusinessException.class);
            assertThat(calls.get()).isEqualTo(1);
        });
    }

    @ParameterizedTest
    @CsvSource({"CPP17,missed-last.cpp,boundary,9,1", "PYTHON3,double-count.py,update,7,4"})
    void ordinaryWrongAnswerRequiresConfirmationAndExplainsOnlyObservedDifferences(
            String language, String file, String focus, int line, String actual) throws Exception {
        String source = new ClassPathResource("wa-pairs/" + file).getContentAsString(StandardCharsets.UTF_8);
        String input = "3\n4 6 4";
        String statement = "读入 n 和 n 个整数，求和为十的无序下标对数量，下标不能相同。2 ≤ n ≤ 100。"
                + "\n样例输入\n" + input + "\n样例输出\n2";
        withAgent(n -> new Choice(focus, line, n == 2 ? input : null), (agent, calls) -> {
            var user = new CurrentUser(1L, "alice", "", UserRole.STUDENT);
            var users = mock(UserIdentityDirectory.class);
            when(users.findIdentity(1L)).thenReturn(user);
            var remote = mock(CoachRemote.class);
            when(remote.submission(10, 1)).thenReturn(new CoachRemote.Submission(1, 7, "v1", source, language));
            when(remote.statement(7, 1)).thenReturn(new CoachRemote.Statement(statement, null));
            when(remote.step(anyString(), any())).thenAnswer(invocation ->
                    agent.step(invocation.getArgument(0), invocation.getArgument(1)));
            var settings = new CoachSettings();
            settings.setEnabled(true);
            settings.setProviderDisclosure("loopback-only");
            var jdbc = CoachAssignmentTests.database();
            var dispatch = new CoachDispatch(jdbc);
            var sessions = new CoachSessions(jdbc, new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())),
                    new CoachAssignments(jdbc, remote), remote, users, settings, Clock.systemUTC());
            var first = sessions.create(user, 10, true, System.currentTimeMillis() + "_" + UUID.randomUUID(),
                    settings.getProviderDisclosure());
            String id = first.id();
            java.util.function.Function<CoachSessions.Accepted, CoachSessions.View> deliver = task -> {
                dispatch.received(task.taskId());
                assertThat(sessions.processOne()).isTrue();
                var view = sessions.read(user, id);
                assertThat(view.status()).isEqualTo("READY");
                return view;
            };
            assertThat(deliver.apply(first).message()).contains("第 " + line + " 行");
            var example = deliver.apply(sessions.action(user, id, CoachSessions.Action.EXAMPLE, "example", null));
            assertThat(example.candidateInput()).isEqualTo(input);
            sessions.predict(user, id, example.candidateId(), "2");
            assertThat(sessions.read(user, id).prediction()).isEqualTo("2");
            assertThatThrownBy(() -> sessions.action(user, id, CoachSessions.Action.EXPLAIN, "early", null))
                    .isInstanceOf(BusinessException.class);
            verify(remote, never()).verify(anyString(), anyLong(), anyLong(), anyLong(), anyString());
            var run = sessions.action(user, id, CoachSessions.Action.RUN, "confirm", example.candidateId());
            // The problem-service boundary is simulated. Outputs are from the two fixture programs and reference.cpp.
            when(remote.verify(run.taskId(), 7, 10, 1, input))
                    .thenReturn(new CoachRemote.Verify(actual + "\n", "2\n", true, "输出不同。"));
            assertThat(deliver.apply(run).message()).contains("核对实现");
            assertThat(sessions.action(user, id, CoachSessions.Action.RUN, "retry", example.candidateId())).isEqualTo(run);
            var explanation = deliver.apply(sessions.action(user, id, CoachSessions.Action.EXPLAIN, "explain", null));
            assertThat(explanation.message()).contains("输出的第 1 行", "第 " + line + " 行");
            assertThat(explanation.actualOutput()).isEqualTo(actual + "\n");
            assertThat(explanation.expectedOutput()).isEqualTo("2\n");
            assertThat(explanation.verified()).isTrue();
            assertThat(explanation.prediction()).isEqualTo("2");
            verify(remote, times(1)).verify(anyString(), anyLong(), anyLong(), anyLong(), anyString());
            assertThat(calls.get()).isEqualTo(3);
        });
    }

    private void withAgent(IntFunction<Choice> replies, BiConsumer<CoachHttpClient, AtomicInteger> test) throws Exception {
        var calls = new AtomicInteger();
        var provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var mapper = new ObjectMapper();
        provider.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            var choice = replies.apply(calls.incrementAndGet());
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
            env.put("AGENT_COACH_LEDGER", ledgerDirectory.resolve("requests.db").toString());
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
                test.accept(new CoachHttpClient(settings, mapper, null), calls);
            } finally {
                agent.destroyForcibly();
                agent.waitFor(10, TimeUnit.SECONDS);
            }
        } finally { provider.stop(0); }
    }
}
