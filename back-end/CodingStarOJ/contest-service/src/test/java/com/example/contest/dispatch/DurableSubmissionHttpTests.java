package com.example.submission.dispatch;

import com.example.common.web.auth.CurrentUserAccess;

import com.example.common.contest.ContestFactsDirectory;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.submission.controller.SubmissionController;
import com.example.problem.service.ContestVisibilityService;

import com.example.submission.service.impl.SubmissionServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Public HTTP contract backed by production mappers and real commit/rollback/row locking. */
class DurableSubmissionHttpTests {
    private DispatchTestStore database;
    private MockMvc client;
    private JudgeDispatchProperties properties;
    private CurrentUserAccess users;
    private ProblemEvaluationDirectory evaluations;
    private SubmissionDispatchStore dispatch;

    @BeforeEach
    void setUp() throws Exception {
        database = new DispatchTestStore();
        properties = new JudgeDispatchProperties();
        properties.setMaxPending(2);
        users = mock(CurrentUserAccess.class);
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(10L, "student", "Student", UserRole.STUDENT));
        evaluations = mock(ProblemEvaluationDirectory.class);
        var facts = new ProblemFactsVO(7L, "a-plus-b", false, "PUBLISHED", List.of(Language.CPP17), true);
        when(evaluations.getFacts("a-plus-b")).thenReturn(facts);
        when(evaluations.capture("a-plus-b")).thenReturn(new ProblemEvaluationVO("f".repeat(64), LocalDateTime.now(),
                new ProblemEvaluationDataVO(1, facts, 1000, 256, ProblemEvaluationDataVO.COMPARISON_POLICY, List.of(), List.of())));
        restartApplication();
    }

    private void restartApplication() {
        var judge = new JudgeProperties();
        dispatch = database.store(judge, properties);
        var service = new SubmissionServiceImpl(database.submissions, database.cases, users, judge, mock(ContestFactsDirectory.class), Clock.systemDefaultZone(), evaluations, dispatch);
        client = MockMvcBuilders.standaloneSetup(new SubmissionController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() { database.close(); }

    private String request(String key, String source) {
        return new JsonMapper().writeValueAsString(java.util.Map.of("problemId", "a-plus-b", "language", "CPP17",
                "sourceCode", source, "idempotencyKey", key));
    }

    private long accept(String key) throws Exception {
        String result = client.perform(post("/api/submissions").contentType("application/json").content(request(key, "int main() {}")))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("WAITING_DISPATCH"))
                .andReturn().getResponse().getContentAsString();
        return new JsonMapper().readTree(result).path("data").path("submissionId").longValue();
    }

    @Test
    void recentSubmissionsRespectTheViewerAndRejudgeBatchesUseAnExclusiveCursor() throws Exception {
        long first = accept("history-original");
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(12L, "other", "Other", UserRole.STUDENT));
        long second = accept("history-other");
        client.perform(get("/api/submissions")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].submissionId").value(second));
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(13L, "staff", "Staff", UserRole.TEACHER));
        client.perform(get("/api/submissions")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].submissionId").value(second))
                .andExpect(jsonPath("$.data[1].submissionId").value(first));

        database.jdbc.update("UPDATE oj_submission SET contest_id = 31");
        assertThat(database.submissions.selectRejudgeBatch(31L, 7L, 0, second, 1))
                .extracting(row -> row.getId()).containsExactly(first);
        assertThat(database.submissions.selectRejudgeBatch(31L, 7L, first, second, 1))
                .extracting(row -> row.getId()).containsExactly(second);
        assertThat(database.submissions.selectRejudgeBatch(32L, 7L, 0, second, 1)).isEmpty();
    }

    @Test
    void aContestAdmissionAndItsPendingEventCommitTogetherAndAFailedEventLeavesTheRequestReusable() throws Exception {
        var contests=mock(ContestFactsDirectory.class);
        when(contests.admit(org.mockito.ArgumentMatchers.eq(3L),org.mockito.ArgumentMatchers.any()))
                .thenAnswer(call -> {
                    com.example.pojo.dto.ContestAdmissionDTO query=call.getArgument(1);
                    return new com.example.pojo.vo.ContestAdmissionVO(3L,7L,10L,query.receivedAt(),
                            com.example.pojo.enums.ContestScoringMode.ICPC,100,false);
                });
        var service=new SubmissionServiceImpl(database.submissions,database.cases,users,new JudgeProperties(),contests,
                Clock.systemDefaultZone(),evaluations,dispatch);
        var http=MockMvcBuilders.standaloneSetup(new SubmissionController(service),
                new com.example.submission.leaderboard.LeaderboardEventsController(
                        new com.example.submission.service.impl.LeaderboardQueryServiceImpl(database.leaderboardEvents, java.time.Clock.systemUTC())))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String body="{\"problemId\":\"a-plus-b\",\"contestId\":3,\"language\":\"CPP17\",\"sourceCode\":\"int main() {}\",\"idempotencyKey\":\"event-failure-retry\"}";
        database.jdbc.execute("ALTER TABLE oj_leaderboard_event ADD CONSTRAINT event_unavailable CHECK (sequence_no<0)");
        http.perform(post("/api/submissions").contentType("application/json").content(body)).andExpect(status().is5xxServerError());
        http.perform(get("/api/submissions")).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        database.jdbc.execute("ALTER TABLE oj_leaderboard_event DROP CONSTRAINT event_unavailable");
        for(int i=0;i<2;i++) http.perform(post("/api/submissions").contentType("application/json").content(body)).andExpect(status().isAccepted());
        String day=java.time.LocalDate.now().toString();
        http.perform(post("/internal/v1/submissions/leaderboard/progress").header("X-Internal-Caller","oj-core")
                        .contentType("application/json").content("{\"contestId\":3,\"startAt\":\""+day+"T00:00:00\",\"endAt\":\""+day+"T23:59:59\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.sequence").value(1))
                .andExpect(jsonPath("$.data.pendingCount").value(1)).andExpect(jsonPath("$.data.complete").value(true));
    }

    @Test
    void anAdmissionUsingAnOlderCaptureWaitsForThePreparedVersionAndKeepsItsContestScoringPolicy() throws Exception {
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("evaluation-change-schema.sql")).execute(database.jdbc.getDataSource());
        var facts=evaluations.getFacts("a-plus-b");
        var target=new ProblemEvaluationVO("e".repeat(64),LocalDateTime.now(),
                new ProblemEvaluationDataVO(1,facts,1000,256,ProblemEvaluationDataVO.COMPARISON_POLICY,List.of(),List.of()));
        when(evaluations.getEvaluation(target.evaluationVersion())).thenReturn(target);
        var changes=new com.example.submission.service.SubmissionEvaluationChanges(database.evaluationChanges,
                database.transactions().getTransactionManager(),evaluations,database.tasks,properties,new JsonMapper(),database.leaderboard);
        var changeClient=MockMvcBuilders.standaloneSetup(new com.example.submission.controller.SubmissionEvaluationChangeController(changes))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        var command=new com.example.pojo.submission.EvaluationChangeCommand(java.util.UUID.randomUUID().toString(),3L,7L,
                target.evaluationVersion(),com.example.pojo.enums.ContestScoringMode.IOI,200,1);
        String body=new JsonMapper().writeValueAsString(command);
        changeClient.perform(post("/internal/v1/submissions/evaluation-changes/prepare")
                        .header("X-Internal-Caller","oj-core").contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("PREPARED"));
        var contests=mock(ContestFactsDirectory.class);
        when(contests.admit(org.mockito.ArgumentMatchers.eq(3L),org.mockito.ArgumentMatchers.any()))
                .thenAnswer(call -> {
                    com.example.pojo.dto.ContestAdmissionDTO query=call.getArgument(1);
                    return new com.example.pojo.vo.ContestAdmissionVO(3L,7L,10L,query.receivedAt(),
                            com.example.pojo.enums.ContestScoringMode.IOI,200,false);
                });
        var judge=new JudgeProperties();
        dispatch=database.store(judge,properties);
        var service=new SubmissionServiceImpl(database.submissions,database.cases,users,judge,contests,
                Clock.systemDefaultZone(),evaluations,dispatch);
        var submissionClient=MockMvcBuilders.standaloneSetup(new SubmissionController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String created=submissionClient.perform(post("/api/submissions").contentType("application/json").content(
                        "{\"problemId\":\"a-plus-b\",\"contestId\":3,\"language\":\"CPP17\",\"sourceCode\":\"int main() {}\",\"idempotencyKey\":\"captured-before-change\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("WAITING_REJUDGE"))
                .andReturn().getResponse().getContentAsString();
        long id=new JsonMapper().readTree(created).path("data").path("submissionId").longValue();
        submissionClient.perform(get("/api/submissions/"+id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.evaluationVersion").value("e".repeat(64)))
                .andExpect(jsonPath("$.data.scoringPolicy").value("CONTEST_IOI_HIDDEN_V1"));
    }

    @Test
    void acceptedWaitingSubmissionSurvivesApplicationRecreationAndKeepsItsFixedBasis() throws Exception {
        long id = accept("request-1");
        restartApplication();
        client.perform(get("/api/submissions/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("WAITING_DISPATCH"))
                .andExpect(jsonPath("$.data.evaluationBasis").value("FIXED"))
                .andExpect(jsonPath("$.data.evaluationVersion").value("f".repeat(64)));
    }

    @Test
    void sameRequestReplaysAfterCapacityOrPermissionDependenciesBecomeUnavailable() throws Exception {
        long id = accept("original");
        properties.setMaxPending(1);
        when(evaluations.getFacts("a-plus-b")).thenThrow(new IllegalStateException("offline"));
        assertThat(accept("original")).isEqualTo(id);
        client.perform(post("/api/submissions").contentType("application/json").content(request("original", "changed")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("IDEMPOTENCY_KEY_CONFLICT")));
        client.perform(get("/api/submissions")).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void dispatchInsertFailureRollsBackAcceptanceAndTheKeyCanBeUsedAfterRepair() throws Exception {
        database.jdbc.execute("ALTER TABLE oj_judge_task ADD CONSTRAINT unavailable_dispatch CHECK (submission_id < 0)");
        client.perform(post("/api/submissions").contentType("application/json").content(request("retry-me", "int main() {}")))
                .andExpect(status().is5xxServerError());
        client.perform(get("/api/submissions")).andExpect(jsonPath("$.data.length()").value(0));
        database.jdbc.execute("ALTER TABLE oj_judge_task DROP CONSTRAINT unavailable_dispatch");
        accept("retry-me");
    }

    @Test
    void capacityRejectionIsExplicitAndCreatesNoSubmission() throws Exception {
        properties.setMaxPending(1);
        accept("one");
        client.perform(post("/api/submissions").contentType("application/json").content(request("two", "int main() {}")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("SUBMISSION_CAPACITY_EXCEEDED")));
        client.perform(get("/api/submissions")).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void concurrentRequestsWithOneKeyCreateOnlyOneAcceptedSubmission() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> accept("same-key"));
            var second = pool.submit(() -> accept("same-key"));
            assertThat(first.get()).isEqualTo(second.get());
        }
        client.perform(get("/api/submissions")).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void durableHandoffRollbackCanBeRedeliveredAndDuplicatesCannotResetProgress() throws Exception {
        long id = accept("handoff");
        String taskId = database.jdbc.queryForObject("SELECT id FROM oj_judge_task WHERE submission_id = ?", String.class, id);
        var message = new JudgeDispatchMessage(1, taskId, id, 0);
        database.jdbc.execute("ALTER TABLE oj_judge_task ADD CONSTRAINT unavailable_inbox CHECK (state <> 'READY')");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> dispatch.receive(message)).isInstanceOf(RuntimeException.class);
        client.perform(get("/api/submissions/" + id)).andExpect(jsonPath("$.data.status").value("WAITING_DISPATCH"));
        database.jdbc.execute("ALTER TABLE oj_judge_task DROP CONSTRAINT unavailable_inbox");
        dispatch.receive(message);
        dispatch.receive(message);
        restartApplication();
        client.perform(get("/api/submissions/" + id)).andExpect(jsonPath("$.data.status").value("QUEUED"));
    }

    @Test
    void differentConcurrentKeysCannotOverbookTheLastCapacitySlot() throws Exception {
        properties.setMaxPending(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var responses = pool.invokeAll(List.of(
                    () -> client.perform(post("/api/submissions").contentType("application/json").content(request("a", "code"))).andReturn().getResponse().getStatus(),
                    () -> client.perform(post("/api/submissions").contentType("application/json").content(request("b", "code"))).andReturn().getResponse().getStatus()));
            assertThat(responses.stream().map(value -> { try { return value.get(); } catch (Exception ex) { throw new RuntimeException(ex); } }).toList())
                    .containsExactlyInAnyOrder(202, 503);
        }
        client.perform(get("/api/submissions")).andExpect(jsonPath("$.data.length()").value(1));
    }
}
