package com.example.submission.dispatch;

import com.example.common.web.auth.CurrentUserAccess;

import com.example.common.contest.ContestFactsDirectory;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.submission.controller.SubmissionController;
import com.example.submission.controller.SubmissionExecutionController;
import com.example.submission.service.SubmissionExecutionService;
import com.example.clients.judge.SandboxSlots;
import com.example.clients.judge.JudgeServiceClient;
import com.example.common.properties.JudgeServiceProperties;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;

import com.example.submission.service.impl.JudgeServiceImpl;
import com.example.submission.service.impl.SubmissionServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import com.example.pojo.enums.Verdict;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Recovery observed through the same public submission HTTP contract as admission. */
class JudgeRecoveryHttpTests {
    private DispatchTestStore database;
    private MockMvc client;
    private SubmissionDispatchStore dispatch;
    private SandboxExecutionService sandbox;
    private DurableJudgeWorker worker;
    private JudgeExecutionStore executions;
    private JudgeExecutionProperties executionProperties;
    private JudgeDispatchProperties properties;
    private JudgeProperties judge;
    private ProblemEvaluationDirectory evaluations;
    private JudgeServiceImpl service;
    private ExecutorService executor;
    private CurrentUserAccess users;
    private final AtomicReference<LocalDateTime> now = new AtomicReference<>(LocalDateTime.of(2030,1,1,12,0));

    @BeforeEach
    void setUp() throws Exception {
        database = new DispatchTestStore();
        properties = new JudgeDispatchProperties();
        judge = new JudgeProperties();
        users = mock(CurrentUserAccess.class);
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(10L, "student", "Student", UserRole.STUDENT));
        var facts = new ProblemFactsVO(7L, "a-plus-b", false, "PUBLISHED", List.of(Language.CPP17, Language.C17, Language.PYTHON3), true);
        var evaluation = new ProblemEvaluationVO("f".repeat(64), LocalDateTime.now(),
                new ProblemEvaluationDataVO(2, facts, 1000, 256, ProblemEvaluationDataVO.COMPARISON_POLICY,
                        List.of(), List.of(new ProblemEvaluationDataVO.Case(1,"1 2\n","3\n",true)),
                        com.example.pojo.vo.ExecutionLimits.forLanguages(facts.supportedLanguages(), 1000, 256)));
        evaluations = mock(ProblemEvaluationDirectory.class);
        when(evaluations.getFacts("a-plus-b")).thenReturn(facts);
        when(evaluations.capture("a-plus-b")).thenReturn(evaluation);
        when(evaluations.getEvaluation("f".repeat(64))).thenReturn(evaluation);
        dispatch = database.store(judge, properties);
        var submissions = new SubmissionServiceImpl(database.submissions, database.cases, users, judge, mock(ContestFactsDirectory.class), Clock.systemDefaultZone(), evaluations, dispatch);
        sandbox = mock(SandboxExecutionService.class);
        executionProperties = new JudgeExecutionProperties();
        var tasks = mock(com.example.submission.mapper.JudgeTaskMapper.class, org.mockito.AdditionalAnswers.delegatesTo(database.tasks));
        when(tasks.databaseNow()).thenAnswer(call -> now.get());
        executions = new JudgeExecutionStore(tasks,database.submissions,database.cases,executionProperties,database.transactions(),dispatch,database.leaderboard);
        client = MockMvcBuilders.standaloneSetup(new SubmissionController(submissions),
                new SubmissionExecutionController(new SubmissionExecutionService(submissions,users,executions)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        service = new JudgeServiceImpl(database.submissions, database.cases, sandbox, new SandboxSlots(judge), mock(ContestFactsDirectory.class), evaluations, executions);
        executor = mock(ExecutorService.class);
        doAnswer(invocation -> { ((Runnable) invocation.getArgument(0)).run(); return null; }).when(executor).execute(any(Runnable.class));
        worker = new DurableJudgeWorker(executions, service, executor, properties, judge, executionProperties);
    }

    @AfterEach
    void close() { database.close(); }

    private long accept() throws Exception {
        return accept("recovery");
    }

    private long accept(String key) throws Exception {
        return accept(key, Language.CPP17, "int main() {}");
    }

    private long accept(String key, Language language, String sourceCode) throws Exception {
        String request = new JsonMapper().writeValueAsString(java.util.Map.of("problemId", "a-plus-b", "language", language.name(),
                "sourceCode", sourceCode, "idempotencyKey", key));
        var response = client.perform(post("/api/submissions").contentType("application/json")
                        .content(request))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        long id = new JsonMapper().readTree(response).path("data").path("submissionId").longValue();
        String taskId = database.jdbc.queryForObject("SELECT id FROM oj_judge_task WHERE submission_id=?",String.class,id);
        dispatch.receive(new JudgeDispatchMessage(1,taskId,id,0));
        return id;
    }

    @ParameterizedTest
    @CsvSource({"C17,1000,256", "PYTHON3,2000,512"})
    void submissionUsesLanguageLimitsAndPublishesTheResult(Language language, long timeMs, long memoryMb) throws Exception {
        String sourceCode = language == Language.PYTHON3 ? "print(sum(map(int, input().split())))" : "#include <stdio.h>\nint main(void) { int a,b; if(scanf(\"%d%d\",&a,&b)!=2)return 1; printf(\"%d\\n\",a+b); }";
        var program = new SandboxExecutionService.CompiledProgram(language, new byte[]{1}, "/work");
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), eq(language), eq(sourceCode)))
                .thenReturn(new SandboxExecutionService.Compilation(true, program, "", ""));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), eq(program),
                eq("1 2\n"), eq(timeMs), eq(memoryMb))).thenReturn(accepted());

        long submissionId = accept("language-limits", language, sourceCode);
        worker.dispatchReady();

        client.perform(get("/api/submissions/" + submissionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.language").value(language.name()))
                .andExpect(jsonPath("$.data.verdict").value("ACCEPTED"));
    }

    @ParameterizedTest
    @EnumSource(value = Language.class, names = {"C17", "PYTHON3"})
    @EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_JUDGE_TEST", matches = "true")
    void submissionsReachFinalVerdictsThroughTheJudgeService(Language language) throws Exception {
        var connection = new JudgeServiceProperties();
        connection.setBaseUrl(System.getenv().getOrDefault("JUDGE_SERVICE_BASE_URL", connection.getBaseUrl()));
        connection.setToken(System.getenv("JUDGE_SERVICE_TOKEN"));
        var liveSandbox = new JudgeServiceClient(connection,
                JsonMapper.builderWithJackson2Defaults().build());
        liveSandbox.requireReady();
        var liveJudge = new JudgeServiceImpl(database.submissions, database.cases, liveSandbox,
                new SandboxSlots(judge), mock(ContestFactsDirectory.class), evaluations, executions);
        var liveWorker = new DurableJudgeWorker(executions, liveJudge, executor, properties, judge, executionProperties);
        var programs = language == Language.PYTHON3 ? java.util.Map.of(
                Verdict.ACCEPTED, "print(sum(map(int, input().split())))",
                Verdict.WRONG_ANSWER, "print(0)",
                Verdict.COMPILE_ERROR, "if True print(0)",
                Verdict.RUNTIME_ERROR, "raise ValueError()",
                Verdict.TIME_LIMIT_EXCEEDED, "while True: pass") : java.util.Map.of(
                Verdict.ACCEPTED, "#include <stdio.h>\nint main(void){int a,b;if(scanf(\"%d%d\",&a,&b)!=2)return 1;printf(\"%d\\n\",a+b);}",
                Verdict.WRONG_ANSWER, "#include <stdio.h>\nint main(void){puts(\"0\");}",
                Verdict.COMPILE_ERROR, "int main(void){return ; invalid syntax}",
                Verdict.TIME_LIMIT_EXCEEDED, "int main(void){for(;;){}}");
        for (var program : programs.entrySet()) {
            long submissionId = accept(program.getKey().name(), language, program.getValue());
            liveWorker.dispatchReady();
            client.perform(get("/api/submissions/" + submissionId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("FINISHED"))
                    .andExpect(jsonPath("$.data.verdict").value(program.getKey().name()));
        }
    }

    @Test
    void lostExecutionResponseRemainsPendingAndExposesUnknownRemoteState() throws Exception {
        long id = accept();
        doAnswer(invocation -> {
            var attempt = invocation.getArgument(0, SandboxExecutionService.ExecutionAttempt.class);
            assertThat(attempt.round()).isEqualTo(0);
            assertThat(attempt.attemptId()).isNotBlank();
            throw new com.example.clients.judge.ExecutionRequestException(
                    com.example.clients.judge.ExecutionRequestException.Reason.CONNECTION_LOST,
                    com.example.clients.judge.ExecutionRequestException.RemoteState.UNKNOWN,
                    new SandboxExecutionService.ExecutionCall(attempt, java.util.UUID.randomUUID().toString()));
        }).when(sandbox).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
        worker.dispatchReady();
        client.perform(get("/api/submissions/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RETRY_PENDING"))
                .andExpect(jsonPath("$.data.verdict").value("PENDING"))
                .andExpect(jsonPath("$.data.evaluatedCaseCount").value(0))
                .andExpect(jsonPath("$.data.cases.length()").value(0));
        client.perform(get("/api/submissions/" + id + "/execution")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.failureCode").value("EXECUTION_STATE_UNKNOWN"));
    }

    @Test
    void executionConnectionFailureRetainsTheAcceptedSubmissionForBoundedRetry() throws Exception {
        long id = accept();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString())).thenThrow(new IllegalStateException("execution connection unavailable"));
        worker.dispatchReady();
        client.perform(get("/api/submissions/"+id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RETRY_PENDING"))
                .andExpect(jsonPath("$.data.verdict").value("PENDING"))
                .andExpect(jsonPath("$.data.evaluationVersion").value("f".repeat(64)))
                .andExpect(jsonPath("$.data.evaluatedCaseCount").value(0))
                .andExpect(jsonPath("$.data.cases.length()").value(0));
    }

    @Test
    void restoredExecutionUsesTheSameFixedBasisAndPublishesOneAtomicResult() throws Exception {
        long id = accept();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString())).thenThrow(new IllegalStateException("offline"))
                .thenReturn(compiled());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString(),anyLong(),anyLong())).thenReturn(accepted());
        worker.dispatchReady();
        now.updateAndGet(value -> value.plusSeconds(11));
        worker.dispatchReady();
        client.perform(get("/api/submissions/"+id)).andExpect(jsonPath("$.data.status").value("FINISHED"))
                .andExpect(jsonPath("$.data.verdict").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.evaluationVersion").value("f".repeat(64)))
                .andExpect(jsonPath("$.data.evaluatedCaseCount").value(1))
                .andExpect(jsonPath("$.data.passedCaseCount").value(1))
                .andExpect(jsonPath("$.data.cases.length()").value(0));
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_submission_result_outbox",Integer.class)).isEqualTo(1);
        assertThat(database.jdbc.queryForObject("SELECT execution_attempts FROM oj_judge_task",Integer.class)).isEqualTo(2);
    }

    @Test
    void expiredOwnerCannotOverwriteNewOwnersCasesOrResultWhenItsResponseArrivesLate() throws Exception {
        long id=accept();
        doReturn(compiled()).when(sandbox).compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString());
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var calls=new AtomicInteger();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString(),anyLong(),anyLong())).thenAnswer(call -> {
            if(calls.incrementAndGet()==1) {
                entered.countDown();
                if(!release.await(15,TimeUnit.SECONDS)) throw new IllegalStateException("Test signal timeout");
                return new SandboxExecutionService.RunResult(false,false,false,0,0,1,512,"wrong late output","",true,1000,1000,1000,512,0,"test");
            }
            return accepted();
        });
        try(var pool=Executors.newSingleThreadExecutor()) {
            var old=pool.submit(worker::dispatchReady);
            try {
                assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
                var other=new DurableJudgeWorker(executions,service,executor,properties,judge,executionProperties);
                // A second instance starts while the first lease is still valid.
                other.dispatchReady();
                assertThat(calls.get()).isEqualTo(1);
                now.updateAndGet(value -> value.plusSeconds(31));
                other.dispatchReady();
                now.updateAndGet(value -> value.plusSeconds(11));
                other.dispatchReady();
            } finally { release.countDown(); }
            old.get(10,TimeUnit.SECONDS);
        }
        client.perform(get("/api/submissions/"+id)).andExpect(jsonPath("$.data.verdict").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.evaluatedCaseCount").value(1))
                .andExpect(jsonPath("$.data.passedCaseCount").value(1))
                .andExpect(jsonPath("$.data.cases.length()").value(0));
        assertTeacherSeesWinningOutput(id);
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_submission_result_outbox",Integer.class)).isEqualTo(1);
    }

    private SandboxExecutionService.Compilation compiled() {
        return new SandboxExecutionService.Compilation(true,new SandboxExecutionService.CompiledProgram(Language.CPP17,new byte[]{1},"/"),"","");
    }

    @Test
    void aNewRoundAndDuplicateMessagesCannotRestoreAnOlderResult() throws Exception {
        long id = accept();
        String oldTask = database.jdbc.queryForObject("SELECT id FROM oj_judge_task WHERE submission_id=?", String.class, id);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(compiled());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenAnswer(call -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Test signal timeout");
                return new SandboxExecutionService.RunResult(false, false, false, 0, 0, 1, 512,
                        "old round output", "", true, 1000, 1000, 1000, 512, 0, "test");
            }
            return accepted();
        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var old = pool.submit(worker::dispatchReady);
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                // Model the existing rejudge transaction at the persisted task/message boundary.
                database.transactions().executeWithoutResult(transaction -> {
                    database.jdbc.update("UPDATE oj_submission SET rejudge_round=1,status='WAITING_DISPATCH',verdict='PENDING' WHERE id=?", id);
                    dispatch.enqueueRejudge(id, 1);
                });
                String currentTask = database.jdbc.queryForObject(
                        "SELECT id FROM oj_judge_task WHERE submission_id=? AND evaluation_round=1", String.class, id);
                dispatch.receive(new JudgeDispatchMessage(1, currentTask, id, 1));
                dispatch.receive(new JudgeDispatchMessage(1, oldTask, id, 0));
                var other = new DurableJudgeWorker(executions, service, executor, properties, judge, executionProperties);
                other.dispatchReady();
                dispatch.receive(new JudgeDispatchMessage(1, currentTask, id, 1));
                dispatch.receive(new JudgeDispatchMessage(1, oldTask, id, 0));
                other.dispatchReady();
            } finally {
                release.countDown();
            }
            old.get(10, TimeUnit.SECONDS);
        }
        client.perform(get("/api/submissions/" + id)).andExpect(jsonPath("$.data.verdict").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.evaluationRound").value(1))
                .andExpect(jsonPath("$.data.evaluatedCaseCount").value(1))
                .andExpect(jsonPath("$.data.passedCaseCount").value(1))
                .andExpect(jsonPath("$.data.cases.length()").value(0));
        assertTeacherSeesWinningOutput(id);
        assertThat(database.jdbc.queryForList("SELECT evaluation_round FROM oj_submission_result_outbox", Long.class)).containsExactly(1L);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void twoWorkersCompetingForOneReadyTaskExecuteItOnlyOnce() throws Exception {
        long id = accept();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(compiled());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenAnswer(call -> {
            entered.countDown();
            if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Test signal timeout");
            return accepted();
        });
        try (var jobs = Executors.newFixedThreadPool(2); var schedulers = Executors.newFixedThreadPool(2)) {
            var first = new DurableJudgeWorker(executions, service, jobs, properties, judge, executionProperties);
            var second = new DurableJudgeWorker(executions, service, jobs, properties, judge, executionProperties);
            var start = new CountDownLatch(1);
            var one = schedulers.submit(() -> { start.await(); first.dispatchReady(); return null; });
            var two = schedulers.submit(() -> { start.await(); second.dispatchReady(); return null; });
            try {
                start.countDown();
                one.get(10, TimeUnit.SECONDS);
                two.get(10, TimeUnit.SECONDS);
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                client.perform(get("/api/submissions/" + id + "/execution"))
                        .andExpect(jsonPath("$.data.executionAttempts").value(1));
            } finally {
                release.countDown();
            }
        }
        client.perform(get("/api/submissions/" + id)).andExpect(jsonPath("$.data.verdict").value("ACCEPTED"));
        verify(sandbox, times(1)).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_submission_result_outbox", Integer.class)).isEqualTo(1);
    }

    @Test
    void rejectedLocalExecutionDoesNotConsumeTheInfrastructureRetryBudget() throws Exception {
        long id = accept();
        doThrow(new RejectedExecutionException("bounded executor full")).when(executor).execute(any(Runnable.class));
        worker.dispatchReady();
        client.perform(get("/api/submissions/" + id + "/execution"))
                .andExpect(jsonPath("$.data.state").value("READY"))
                .andExpect(jsonPath("$.data.executionAttempts").value(0))
                .andExpect(jsonPath("$.data.cycleAttempts").value(0));
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; }).when(executor).execute(any(Runnable.class));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(compiled());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenReturn(accepted());
        worker.dispatchReady();
        client.perform(get("/api/submissions/" + id)).andExpect(jsonPath("$.data.verdict").value("ACCEPTED"));
        client.perform(get("/api/submissions/" + id + "/execution"))
                .andExpect(jsonPath("$.data.attempt").value(2))
                .andExpect(jsonPath("$.data.executionAttempts").value(1));
    }

    @Test
    void aTeacherRetryFromAnOlderRoundCannotRestartTheCurrentExhaustedRound() throws Exception {
        long id = accept();
        executionProperties.setMaxRetries(0);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenThrow(new IllegalStateException("offline"));
        worker.dispatchReady();
        database.transactions().executeWithoutResult(transaction -> {
            database.jdbc.update("UPDATE oj_submission SET rejudge_round=1,status='WAITING_DISPATCH',verdict='PENDING' WHERE id=?", id);
            dispatch.enqueueRejudge(id, 1);
        });
        String task = database.jdbc.queryForObject(
                "SELECT id FROM oj_judge_task WHERE submission_id=? AND evaluation_round=1", String.class, id);
        dispatch.receive(new JudgeDispatchMessage(1, task, id, 1));
        worker.dispatchReady();
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(11L, "teacher", "Teacher", UserRole.TEACHER));
        client.perform(post("/api/submissions/" + id + "/retry").contentType("application/json")
                        .content("{\"expectedRound\":0,\"expectedAttempt\":1,\"requestId\":\"419e842c-88e3-444f-b4a1-a5b2e23b67aa\",\"reason\":\"Old page request\"}"))
                .andExpect(status().isConflict());
        client.perform(get("/api/submissions/" + id + "/execution"))
                .andExpect(jsonPath("$.data.evaluationRound").value(1))
                .andExpect(jsonPath("$.data.state").value("EXHAUSTED"));
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_judge_execution_audit WHERE event_type='TEACHER_RETRY'", Integer.class)).isZero();
    }

    @Test
    void exhaustedExecutionHasAQueryableCauseAndAnAuditedTeacherRetry() throws Exception {
        long id=accept();
        executionProperties.setMaxRetries(0);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString())).thenThrow(new IllegalStateException("offline"));
        worker.dispatchReady();
        client.perform(get("/api/submissions/"+id+"/execution")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("EXHAUSTED"))
                .andExpect(jsonPath("$.data.executionAttempts").value(1))
                .andExpect(jsonPath("$.data.failureCode").value("EXECUTION_UNAVAILABLE"))
                .andExpect(jsonPath("$.data.teacherRetryAllowed").value(false));
        String retry="{\"expectedRound\":0,\"expectedAttempt\":1,\"requestId\":\"419e842c-88e3-444f-b4a1-a5b2e23b67aa\",\"reason\":\"Execution service repaired\"}";
        client.perform(post("/api/submissions/"+id+"/retry").contentType("application/json").content(retry))
                .andExpect(status().isForbidden());
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(11L,"teacher","Teacher",UserRole.TEACHER));
        client.perform(get("/api/submissions/"+id+"/execution")).andExpect(jsonPath("$.data.teacherRetryAllowed").value(true));
        client.perform(post("/api/submissions/"+id+"/retry").contentType("application/json").content(retry))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.state").value("READY"));
        // Lost command response can replay; it cannot create another recovery cycle.
        client.perform(post("/api/submissions/"+id+"/retry").contentType("application/json").content(retry))
                .andExpect(status().isAccepted());
        client.perform(post("/api/submissions/"+id+"/retry").contentType("application/json")
                .content(retry.replace("419e842c","519e842c"))).andExpect(status().isConflict());
        doReturn(compiled()).when(sandbox).compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString(),anyLong(),anyLong())).thenReturn(accepted());
        worker.dispatchReady();
        client.perform(get("/api/submissions/"+id)).andExpect(jsonPath("$.data.verdict").value("ACCEPTED"));
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_judge_execution_audit WHERE event_type='TEACHER_RETRY'",Integer.class)).isEqualTo(1);
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_submission_result_outbox",Integer.class)).isEqualTo(2);
    }

    @Test
    void secondBatchFailureRollsBackFirstBatchAndRetryPublishesAllCases() throws Exception {
        var facts = evaluations.getFacts("a-plus-b");
        var cases = java.util.stream.IntStream.rangeClosed(1, 21)
                .mapToObj(i -> new ProblemEvaluationDataVO.Case(i, "1 2\n", "3\n", true)).toList();
        var evaluation = new ProblemEvaluationVO("f".repeat(64), LocalDateTime.now(),
                new ProblemEvaluationDataVO(2, facts, 1000, 256, ProblemEvaluationDataVO.COMPARISON_POLICY,
                        List.of(), cases, com.example.pojo.vo.ExecutionLimits.forLanguages(facts.supportedLanguages(), 1000, 256)));
        when(evaluations.capture("a-plus-b")).thenReturn(evaluation);
        when(evaluations.getEvaluation(evaluation.evaluationVersion())).thenReturn(evaluation);
        long id = accept();
        doReturn(compiled()).when(sandbox).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(accepted());
        database.jdbc.execute("ALTER TABLE oj_submission_case ADD CONSTRAINT reject_last CHECK (case_index < 21)");

        worker.dispatchReady();

        client.perform(get("/api/submissions/" + id)).andExpect(jsonPath("$.data.status").value("RETRY_PENDING"));
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_submission_case", Integer.class)).isZero();
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_submission_result_outbox", Integer.class)).isZero();

        database.jdbc.execute("ALTER TABLE oj_submission_case DROP CONSTRAINT reject_last");
        now.updateAndGet(value -> value.plusSeconds(11));
        worker.dispatchReady();
        client.perform(get("/api/submissions/" + id)).andExpect(jsonPath("$.data.verdict").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.evaluatedCaseCount").value(21))
                .andExpect(jsonPath("$.data.passedCaseCount").value(21))
                .andExpect(jsonPath("$.data.cases.length()").value(0));
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_submission_result_outbox", Integer.class)).isOne();
    }

    @Test
    void resultOutboxFailureRollsBackBothFinalVerdictAndCases() throws Exception {
        long id=accept();
        doReturn(compiled()).when(sandbox).compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString(),anyLong(),anyLong())).thenReturn(accepted());
        database.jdbc.execute("ALTER TABLE oj_submission_result_outbox ADD CONSTRAINT unavailable_result CHECK (attempt < 0)");
        worker.dispatchReady();
        client.perform(get("/api/submissions/"+id)).andExpect(jsonPath("$.data.status").value("RETRY_PENDING"))
                .andExpect(jsonPath("$.data.evaluatedCaseCount").value(0))
                .andExpect(jsonPath("$.data.cases.length()").value(0));
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_submission_result_outbox",Integer.class)).isZero();
        database.jdbc.execute("ALTER TABLE oj_submission_result_outbox DROP CONSTRAINT unavailable_result");
        now.updateAndGet(value -> value.plusSeconds(11));
        worker.dispatchReady();
        client.perform(get("/api/submissions/"+id)).andExpect(jsonPath("$.data.verdict").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.evaluatedCaseCount").value(1))
                .andExpect(jsonPath("$.data.passedCaseCount").value(1))
                .andExpect(jsonPath("$.data.cases.length()").value(0));
    }

    @Test
    void independentHeartbeatKeepsOwnershipWhileWaitingForASandboxSlot() throws Exception {
        long id=accept();
        var oneSlot=new JudgeProperties(); oneSlot.setMaxConcurrentJobs(1);
        var slots=new SandboxSlots(oneSlot);
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        // Hold the shared sandbox permit as an AI validation task would.
        try(var pool=Executors.newFixedThreadPool(2)) {
            var blocker=pool.submit(() -> slots.run(() -> {
                entered.countDown();
                try { if(!release.await(15,TimeUnit.SECONDS)) throw new IllegalStateException("Test signal timeout"); }
                catch(InterruptedException e) { Thread.currentThread().interrupt();throw new IllegalStateException(e); }
            }));
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var evaluations=mock(ProblemEvaluationDirectory.class);
            var facts=new ProblemFactsVO(7L,"a-plus-b",false,"PUBLISHED",List.of(Language.CPP17),true);
            when(evaluations.getEvaluation("f".repeat(64))).thenReturn(new ProblemEvaluationVO("f".repeat(64),now.get(),
                    new ProblemEvaluationDataVO(1,facts,1000,256,ProblemEvaluationDataVO.COMPARISON_POLICY,List.of(),
                            List.of(new ProblemEvaluationDataVO.Case(1,"1 2\n","3\n",true)))));
            var waitingService=new JudgeServiceImpl(database.submissions, database.cases, sandbox, slots, mock(ContestFactsDirectory.class), evaluations, executions);
            worker=new DurableJudgeWorker(executions,waitingService,executor,properties,judge,executionProperties);
            var started=new CountDownLatch(1);
            doAnswer(call -> { started.countDown();((Runnable)call.getArgument(0)).run();return null; }).when(executor).execute(any(Runnable.class));
            when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString())).thenReturn(compiled());
            when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString(),anyLong(),anyLong())).thenReturn(accepted());
            var waiting=pool.submit(worker::dispatchReady);
            try {
                assertThat(started.await(10,TimeUnit.SECONDS)).isTrue();
                now.updateAndGet(value -> value.plusSeconds(25));
                worker.renewActive();
                now.updateAndGet(value -> value.plusSeconds(10));
                new DurableJudgeWorker(executions,service,executor,properties,judge,executionProperties).dispatchReady();
                client.perform(get("/api/submissions/"+id)).andExpect(jsonPath("$.data.status").value("QUEUED"));
                verify(sandbox,never()).compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString());
            } finally { release.countDown(); }
            blocker.get(10,TimeUnit.SECONDS);waiting.get(10,TimeUnit.SECONDS);
        }
        client.perform(get("/api/submissions/"+id)).andExpect(jsonPath("$.data.verdict").value("ACCEPTED"));
        assertThat(database.jdbc.queryForObject("SELECT execution_attempts FROM oj_judge_task",Integer.class)).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(value=Verdict.class,names={"COMPILE_ERROR","RUNTIME_ERROR","TIME_LIMIT_EXCEEDED","WRONG_ANSWER","MEMORY_LIMIT_EXCEEDED"})
    void ordinaryProgramFailuresFinishWithoutAutomaticInfrastructureRetry(Verdict verdict) throws Exception {
        long id=accept();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString())).thenReturn(verdict==Verdict.COMPILE_ERROR
                ? new SandboxExecutionService.Compilation(false,null,"syntax error","Compile error") : compiled());
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString(),anyLong(),anyLong())).thenReturn(
                new SandboxExecutionService.RunResult(verdict==Verdict.TIME_LIMIT_EXCEEDED,verdict==Verdict.MEMORY_LIMIT_EXCEEDED,
                        false,verdict==Verdict.RUNTIME_ERROR ? 1 : 0,0,1,512,"wrong","",true,1000,1000,1000,512,0,"test"));
        worker.dispatchReady();
        now.updateAndGet(value -> value.plusMinutes(5));
        worker.dispatchReady();
        client.perform(get("/api/submissions/"+id)).andExpect(jsonPath("$.data.status").value("FINISHED"))
                .andExpect(jsonPath("$.data.verdict").value(verdict.name()));
        client.perform(get("/api/submissions/"+id+"/execution")).andExpect(jsonPath("$.data.executionAttempts").value(1))
                .andExpect(jsonPath("$.data.teacherRetryAllowed").value(false));
        verify(sandbox,times(1)).compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString());
    }

    @Test
    void defaultBudgetExhaustsAfterFourExecutionsWithPersistedTenTwentyFortySecondBackoff() throws Exception {
        long id=accept();
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString())).thenThrow(new IllegalStateException("offline"));
        for(int delay : new int[]{10,20,40}) {
            worker.dispatchReady();
            client.perform(get("/api/submissions/"+id+"/execution"))
                    .andExpect(jsonPath("$.data.nextRetryAt").value(now.get().plusSeconds(delay).toString()))
                    .andExpect(jsonPath("$.data.retryAfterMs").value(delay * 1000))
                    .andExpect(jsonPath("$.data.maxAttempts").value(4));
            now.updateAndGet(value -> value.plusSeconds(delay));
            executionProperties.setMaxRetries(10);
        }
        worker.dispatchReady();
        now.updateAndGet(value -> value.plusHours(1));
        worker.dispatchReady();
        client.perform(get("/api/submissions/"+id+"/execution"))
                .andExpect(jsonPath("$.data.state").value("EXHAUSTED"))
                .andExpect(jsonPath("$.data.executionAttempts").value(4))
                .andExpect(jsonPath("$.data.maxAttempts").value(4))
                .andExpect(jsonPath("$.data.audit.length()").value(0));
        verify(sandbox,times(4)).compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString());
    }

    @Test
    void exhaustedRetryCannotBypassAdmissionCapacityOrExposeAnotherStudentsHistory() throws Exception {
        long id=accept();
        executionProperties.setMaxRetries(0);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class),any(),anyString())).thenThrow(new IllegalStateException("offline"));
        worker.dispatchReady();
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(20L,"other","Other",UserRole.STUDENT));
        client.perform(get("/api/submissions/"+id+"/execution")).andExpect(status().isNotFound());
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(10L,"student","Student",UserRole.STUDENT));
        properties.setMaxPending(1);
        accept("fills-capacity");
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(11L,"teacher","Teacher",UserRole.TEACHER));
        client.perform(post("/api/submissions/"+id+"/retry").contentType("application/json")
                        .content("{\"expectedRound\":0,\"expectedAttempt\":1,\"requestId\":\"419e842c-88e3-444f-b4a1-a5b2e23b67aa\",\"reason\":\"Repaired\"}"))
                .andExpect(status().isServiceUnavailable());
        client.perform(get("/api/submissions/"+id+"/execution")).andExpect(jsonPath("$.data.state").value("EXHAUSTED"));
        assertThat(database.jdbc.queryForObject("SELECT COUNT(*) FROM oj_judge_execution_audit WHERE event_type='TEACHER_RETRY'",Integer.class)).isZero();
    }

    private void assertTeacherSeesWinningOutput(long id) throws Exception {
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(11L, "teacher", "Teacher", UserRole.TEACHER));
        client.perform(get("/api/submissions/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cases.length()").value(1))
                .andExpect(jsonPath("$.data.cases[0].actualOutput").value("3\n"));
    }

    private SandboxExecutionService.RunResult accepted() {
        return new SandboxExecutionService.RunResult(false,false,false,0,0,1,512,"3\n","",true,1000,1000,1000,512,0,"test");
    }
}
