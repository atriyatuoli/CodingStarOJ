package com.example.judge.web;

import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ExecutionControllerTests {
    private final ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
    private final SandboxExecutionService execution = mock(SandboxExecutionService.class);
    private final JudgeProperties judge = new JudgeProperties();
    private final JudgeServiceProperties service = new JudgeServiceProperties();
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        service.setToken("test-only-judge-token-never-a-real-secret");
        judge.setMaxConcurrentJobs(1);
        mvc = MockMvcBuilders.standaloneSetup(new ExecutionController(execution, judge))
                .setControllerAdvice(new ExecutionExceptionHandler())
                .addFilters(new ExecutionAccessFilter(service, judge, mapper)).build();
    }

    @Test
    void refusesProtocolPathMismatchBeforeParsingV2() throws Exception {
        mvc.perform(auth(post("/internal/v2/compilations")).content("{"))
                .andExpect(status().isConflict());
        verifyNoInteractions(execution);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missingCall", "negativeRound", "unsafeTask", "unsafeAttempt", "unsafeExecution"})
    void rejectsInvalidV2CorrelationBeforeRunningPrograms(String fault) throws Exception {
        var call = new SandboxExecutionService.ExecutionCall(
                new SandboxExecutionService.ExecutionAttempt("task-71", 3L, "12"), java.util.UUID.randomUUID().toString());
        var body = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(
                new SandboxExecutionService.CompileRequestV2(call, Language.CPP17, "private source"));
        var callNode = (tools.jackson.databind.node.ObjectNode) body.get("call");
        var attempt = (tools.jackson.databind.node.ObjectNode) callNode.get("attempt");
        switch (fault) {
            case "missingCall" -> body.remove("call");
            case "negativeRound" -> attempt.put("round", -1);
            case "unsafeTask" -> attempt.put("taskId", "task\nprivate source");
            case "unsafeAttempt" -> attempt.put("attemptId", "../private-token");
            case "unsafeExecution" -> callNode.put("executionId", "../private-token");
            default -> throw new AssertionError(fault);
        }
        mvc.perform(post("/internal/v2/compilations")
                        .header(SandboxExecutionService.TOKEN_HEADER, service.getToken())
                        .header("X-Judge-Protocol", "execution-v2").contentType("application/json")
                        .content(mapper.writeValueAsBytes(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid execution request"));
        verifyNoInteractions(execution);
    }

    @Test
    void acceptsV2AndEchoesAttemptAndCallWhileKeepingV1Available() throws Exception {
        var call = new SandboxExecutionService.ExecutionCall(
                new SandboxExecutionService.ExecutionAttempt("task-71", 3L, "12"), java.util.UUID.randomUUID().toString());
        when(execution.compile(anyString(), any(), anyString()))
                .thenReturn(new SandboxExecutionService.Compilation(false, null, "compiler output", "Compile error"));
        when(execution.compile(any(SandboxExecutionService.ExecutionCall.class), any(), anyString()))
                .thenReturn(new SandboxExecutionService.Compilation(false, null, "compiler output", "Compile error"));
        var request = new SandboxExecutionService.CompileRequestV2(call, Language.CPP17, "int main(){}");
        mvc.perform(post("/internal/v2/compilations")
                        .header(SandboxExecutionService.TOKEN_HEADER, service.getToken())
                        .header("X-Judge-Protocol", SandboxExecutionService.CURRENT_VERSION)
                        .contentType("application/json").content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Judge-Protocol", "execution-v2"))
                .andExpect(jsonPath("$.data.call.attempt.taskId").value("task-71"))
                .andExpect(jsonPath("$.data.call.attempt.round").value(3))
                .andExpect(jsonPath("$.data.call.attempt.attemptId").value("12"))
                .andExpect(jsonPath("$.data.call.executionId").value(call.executionId()))
                .andExpect(jsonPath("$.data.result.success").value(false));
        mvc.perform(auth(post("/internal/v1/compilations"))
                        .content(mapper.writeValueAsBytes(new SandboxExecutionService.CompileRequest("legacy", Language.CPP17, "int main(){}"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(false));
    }

    @Test
    void rejectsUnauthorizedBeforeParsingAndKeepsLivenessPublic() throws Exception {
        mvc.perform(post("/internal/v1/compilations").contentType("application/json").content("{"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("UP"));
        verifyNoInteractions(execution);
    }

    @Test
    void requiresVersionAndProtectsReadiness() throws Exception {
        mvc.perform(get("/internal/v1/health").header(SandboxExecutionService.TOKEN_HEADER, service.getToken()))
                .andExpect(status().isConflict());
        mvc.perform(auth(get("/internal/v1/health"))).andExpect(status().isOk())
                .andExpect(header().string("X-Judge-Protocol", SandboxExecutionService.VERSION))
                .andExpect(jsonPath("$.data.status").value("READY"));
        verify(execution).requireReady();
    }

    @Test
    void validatesUtf8SourceBytesBeforeCompilation() throws Exception {
        judge.setMaxSourceBytes(8);
        var request = new SandboxExecutionService.CompileRequest("submission-1", Language.CPP17, "中文中文");
        mvc.perform(auth(post("/internal/v1/compilations")).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(execution);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/work", "/"})
    void runsC17OnlyWithTheNativeArtifactDestination(String destination) throws Exception {
        var program = new SandboxExecutionService.CompiledProgram(Language.C17, new byte[]{1}, destination);
        var request = new SandboxExecutionService.RunRequest("submission-1", program, "", 1000, 256);
        mvc.perform(auth(post("/internal/v1/runs")).content(mapper.writeValueAsBytes(request)))
                .andExpect(destination.equals("/work") ? status().isOk() : status().isBadRequest());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "PYTHON3, /work, 120000, 4096, 200", "PYTHON3, /work, 120001, 4096, 400",
            "PYTHON3, /work, 120000, 4097, 400", "PYTHON3, /, 120000, 4096, 400",
            "JAVA21, /, 60001, 2048, 400", "C17, /work, 60000, 2049, 400"
    })
    void validatesEffectiveLimitsPerLanguage(Language language, String destination, long time, long memory,
                                            int expectedStatus) throws Exception {
        var program = new SandboxExecutionService.CompiledProgram(language, new byte[]{1}, destination);
        var request = new SandboxExecutionService.RunRequest("submission-1", program, "", time, memory);
        mvc.perform(auth(post("/internal/v1/runs")).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().is(expectedStatus));
    }

    @Test
    void rejectsUntrustedArtifactPathsAndResourceLimits() throws Exception {
        var program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/etc");
        var request = new SandboxExecutionService.RunRequest("submission-1", program, "", 1000, 256);
        mvc.perform(auth(post("/internal/v1/runs")).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isBadRequest());
        program = new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work");
        request = new SandboxExecutionService.RunRequest("submission-1", program, "", 60_001, 256);
        mvc.perform(auth(post("/internal/v1/runs")).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(execution);
    }

    @Test
    void rejectsOversizedBodiesAndSanitizesDockerErrors() throws Exception {
        service.setMaxMessageBytes(1024);
        setup();
        mvc.perform(auth(post("/internal/v1/compilations")).content("x".repeat(1025)))
                .andExpect(status().isPayloadTooLarge());
        doThrow(new IllegalStateException("private-docker-address-and-credentials")).when(execution).requireReady();
        mvc.perform(auth(get("/internal/v1/health"))).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Execution unavailable"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("credentials"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"coach", "self-run"})
    void lowPriorityWorkReservesTheLastSlotForOrdinaryJudgeWork(String workload) throws Exception {
        judge.setMaxConcurrentJobs(2);
        mvc = MockMvcBuilders.standaloneSetup(new ExecutionController(execution, judge))
                .addFilters(new ExecutionAccessFilter(service, judge, mapper)).build();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(execution.compile(anyString(), any(), anyString())).thenAnswer(call -> {
            if ("first".equals(call.getArgument(0))) {
                entered.countDown();
                if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Timed out");
            }
            return new SandboxExecutionService.Compilation(false, null, "", "Compile error");
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> performCompilation("first", workload));
            try {
                assertThat(entered.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(performCompilation("next", "self-run")).isEqualTo(429);
                assertThat(performCompilation("coach-next", "coach")).isEqualTo(429);
                assertThat(performCompilation("normal", null)).isEqualTo(200);
            } finally {
                release.countDown();
            }
            assertThat(first.get(2, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(performCompilation("later", workload)).isEqualTo(200);
        }
    }

    @Test
    void singleSlotNodeRefusesSelfRunBeforeReadingTheProgram() throws Exception {
        mvc.perform(auth(post("/internal/v1/runs")).header("X-Judge-Workload", "self-run").content("{"))
                .andExpect(status().isTooManyRequests());
        verifyNoInteractions(execution);
    }

    private int performCompilation(String owner, String workload) throws Exception {
        var request = auth(post("/internal/v1/compilations")).content(mapper.writeValueAsBytes(
                new SandboxExecutionService.CompileRequest(owner, Language.CPP17, "source")));
        if (workload != null) request.header("X-Judge-Workload", workload);
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    @Test
    void sharesOneNodeBudgetAcrossConcurrentCallers() throws Exception {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        when(execution.compile(anyString(), any(), anyString())).thenAnswer(call -> {
            maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
            try { Thread.sleep(20); } finally { active.decrementAndGet(); }
            return new SandboxExecutionService.Compilation(false, null, "", "Compile error");
        });
        byte[] request = mapper.writeValueAsBytes(new SandboxExecutionService.CompileRequest("submission-1", Language.CPP17, "int main(){}"));
        try (var pool = Executors.newFixedThreadPool(3)) {
            var futures = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 6; i++) futures.add(pool.submit(() -> {
                try { mvc.perform(auth(post("/internal/v1/compilations")).content(request)).andExpect(status().isOk()); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }));
            for (var future : futures) future.get();
        }
        assertThat(maximum.get()).isEqualTo(1);
    }

    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request) {
        return request.header(SandboxExecutionService.TOKEN_HEADER, service.getToken())
                .header("X-Judge-Protocol", SandboxExecutionService.VERSION).contentType("application/json");
    }
}
