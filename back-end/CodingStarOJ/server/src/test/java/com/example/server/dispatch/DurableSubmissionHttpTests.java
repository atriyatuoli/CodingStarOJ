package com.example.server.dispatch;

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
import com.example.server.controller.SubmissionController;
import com.example.server.service.ContestVisibilityService;
import com.example.server.service.UserService;
import com.example.server.service.impl.SubmissionServiceImpl;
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
    private UserService users;
    private ProblemEvaluationDirectory evaluations;
    private SubmissionDispatchStore dispatch;

    @BeforeEach
    void setUp() throws Exception {
        database = new DispatchTestStore();
        properties = new JudgeDispatchProperties();
        properties.setMaxPending(2);
        users = mock(UserService.class);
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
        var service = new SubmissionServiceImpl(database.submissions, database.cases, users, judge,
                mock(ContestFactsDirectory.class), mock(ContestVisibilityService.class), Clock.systemDefaultZone(), evaluations, dispatch);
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
