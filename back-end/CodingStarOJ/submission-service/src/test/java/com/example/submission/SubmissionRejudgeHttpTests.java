package com.example.submission;

import com.example.pojo.enums.ContestScoringMode;
import com.example.submission.dispatch.SubmissionRuntimeDiagnostics;
import com.example.submission.mapper.LeaderboardEventMapper;
import com.example.pojo.enums.Language;
import com.example.pojo.submission.LeaderboardEvents;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Public command and fact HTTP seams with real owned SQL/transactions and an external owner fixture. */
@SpringBootTest(classes=SubmissionApplication.class,properties={
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:submission-rejudge;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.hikari.maximum-pool-size=1", "spring.datasource.hikari.minimum-idle=1", "spring.datasource.hikari.connection-timeout=250",
        "spring.sql.init.mode=never", "spring.rabbitmq.dynamic=false",
        "management.endpoint.health.group.readiness.include=readinessState",
        "judge.dispatch.publisher-enabled=false", "judge.dispatch.consumer-enabled=false", "judge.dispatch.worker-enabled=false",
        "judge.dispatch.max-pending=1", "service.internal.caller-tokens.oj-core=fixture-core-token",
        "service.internal.coach-token=fixture-coach-token"})
@AutoConfigureMockMvc
class SubmissionRejudgeHttpTests {
    private static final JsonMapper JSON=JsonMapper.builderWithJackson2Defaults().build();
    private static final ProblemEvaluationVO EVALUATION=evaluation();
    private static final ProblemEvaluationVO OLDER_EVALUATION=evaluation("1 1","2");
    private static final HttpServer OWNER=owner();
    private static volatile boolean blockOwner;
    private static volatile java.util.concurrent.CountDownLatch ownerEntered;
    private static volatile java.util.concurrent.CountDownLatch ownerRelease;
    @Autowired private MockMvc client;
    @Autowired private JdbcTemplate database;
    @Autowired private SubmissionRuntimeDiagnostics diagnostics;
    @Autowired private LeaderboardEventMapper events;
    @Autowired private DataSource dataSource;
    @Autowired private com.example.submission.service.SubmissionEvaluationChanges recovery;

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("problem-service.base-url",()->"http://127.0.0.1:"+OWNER.getAddress().getPort());
        registry.add("problem-service.discovery-enabled",()->false);
        registry.add("problem-service.token",()->"fixture-submission-token");
    }

    @AfterAll static void stopOwner() { OWNER.stop(0); }

    @BeforeEach void setUp() {
        blockOwner=false;
        new ResourceDatabasePopulator(new ClassPathResource("owned-schema.sql"),new ClassPathResource("evaluation-change-schema.sql"),
                new ClassPathResource("leaderboard-events-schema.sql")).execute(dataSource);
        for (String table:List.of("oj_submission_evaluation_member","oj_submission_evaluation_change","oj_submission_rejudge_fence","oj_submission_rejudge_request","oj_submission_result_outbox","oj_judge_execution_audit",
                "oj_judge_task","oj_submission_case","oj_submission","oj_submission_admission","oj_leaderboard_event","oj_leaderboard_stream")) {
            database.execute("DELETE FROM "+table);
        }
        database.execute("INSERT INTO oj_submission_admission(id) VALUES(1)");
        database.execute("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,
                contest_id,rejudge_round,evaluation_version,evaluation_scoring_policy,evaluation_problem_score,created_at)
                VALUES(101,11,7,'a-plus-b','CPP17','fixture-source','FINISHED','ACCEPTED',3,3,
                'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb','ICPC_V1',100,'2026-10-24 12:00:00')
                """);
    }

    @Test
    void coachOnlyReadsTheOwnersOrdinaryVersionedFinalWrongAnswer() throws Exception {
        database.execute("UPDATE oj_submission SET contest_id=null,verdict='WRONG_ANSWER' WHERE id=101");
        var route="/internal/coach/submissions/101";
        var get=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route)
                .param("userId","11").header("X-Internal-Caller","oj-coach").header("X-Internal-Token","fixture-coach-token");
        client.perform(get).andExpect(status().isOk()).andExpect(jsonPath("$.data.sourceCode").value("fixture-source"))
                .andExpect(jsonPath("$.data.problemId").value(7));
        client.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route)
                .param("userId","12").header("X-Internal-Caller","oj-coach").header("X-Internal-Token","fixture-coach-token"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.data.sourceCode").doesNotExist());
        database.execute("UPDATE oj_submission SET evaluation_version=null WHERE id=101");
        client.perform(get).andExpect(status().isOk()).andExpect(jsonPath("$.data.evaluationVersion").doesNotExist());
        for(String change:List.of("status='RUNNING'", "verdict='ACCEPTED'", "contest_id=3", "test_submission=true")) {
            database.execute("UPDATE oj_submission SET status='FINISHED',verdict='WRONG_ANSWER',contest_id=null,"
                    +"test_submission=false,evaluation_version='"+"b".repeat(64)+"' WHERE id=101");
            database.execute("UPDATE oj_submission SET "+change+" WHERE id=101");
            client.perform(get).andExpect(status().isNotFound()).andExpect(jsonPath("$.data.sourceCode").doesNotExist());
        }
    }

    @Test
    void aNewRoundIsReplayedDurablyWithAuthoritativePendingProgress() throws Exception {
        var command=command(UUID.randomUUID().toString(),100);
        apply(command).andExpect(status().isOk());
        request("/internal/v1/submissions/leaderboard/progress",
                "{\"contestId\":3,\"startAt\":\"2026-10-24T11:00:00\",\"endAt\":\"2026-10-24T13:00:00\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.sequence").value(1))
                .andExpect(jsonPath("$.data.pendingCount").value(1)).andExpect(jsonPath("$.data.complete").value(true));
        request("/internal/v1/submissions/leaderboard/replay", "{\"contestId\":3,\"after\":0,\"through\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.events.length()").value(1))
                .andExpect(jsonPath("$.data.events[0].sequence").value(1))
                .andExpect(jsonPath("$.data.events[0].fact.submissionId").value(101))
                .andExpect(jsonPath("$.data.events[0].fact.evaluationRound").value(4))
                .andExpect(jsonPath("$.data.events[0].fact.evaluationPending").value(true))
                .andExpect(jsonPath("$.data.events[0].fact.sourceCode").doesNotExist());
        apply(command).andExpect(status().isOk());
        request("/internal/v1/submissions/leaderboard/replay", "{\"contestId\":3,\"after\":0,\"through\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.events.length()").value(1));
    }

    @Test
    void replayRejectsAnUnknownEpochOrFutureCursorAndFailsClosedOnAnEventGap() throws Exception {
        apply(command(UUID.randomUUID().toString(), 100)).andExpect(status().isOk());
        var path = "/internal/v1/submissions/leaderboard/replay";
        request(path, """
                {"contestId":3,"after":0,"through":1,"epoch":"00000000-0000-0000-0000-000000000000"}
                """).andExpect(status().isConflict());
        request(path, """
                {"contestId":3,"after":0,"through":2}
                """).andExpect(status().isConflict());
        database.update("DELETE FROM oj_leaderboard_event WHERE contest_id = 3 AND sequence_no = 1");
        request(path, """
                {"contestId":3,"after":0,"through":1}
                """).andExpect(status().isServiceUnavailable());
    }

    @Test
    void publicationAndReplayUseTheSamePendingFactAndOnlyCurrentLeaseCanAcknowledge() throws Exception {
        apply(command(UUID.randomUUID().toString(), 100)).andExpect(status().isOk());
        var event = events.due(10).getFirst().event();
        var replay = request("/internal/v1/submissions/leaderboard/replay", """
                {"contestId":3,"after":0,"through":1}
                """).andExpect(status().isOk()).andReturn();
        var body = JSON.readTree(replay.getResponse().getContentAsByteArray());
        assertThat(JSON.treeToValue(body.path("data").path("events").get(0), LeaderboardEvents.Event.class))
                .isEqualTo(event);
        assertThat(events.claim(event.eventId(), "first", 30000)).isOne();
        assertThat(events.claim(event.eventId(), "second", 30000)).isZero();
        assertThat(events.due(10)).isEmpty();
        assertThat(events.defer(event.eventId(), "first", 30000)).isOne();
        assertThat(events.due(10)).isEmpty();
        database.execute("UPDATE oj_leaderboard_event SET next_publish_at = CURRENT_TIMESTAMP(6)");
        assertThat(events.due(10)).hasSize(1);
        assertThat(events.claim(event.eventId(), "second", 30000)).isOne();
        assertThat(events.confirm(event.eventId(), "first")).isZero();
        assertThat(events.defer(event.eventId(), "first", 30000)).isZero();
        assertThat(events.confirm(event.eventId(), "second")).isOne();
        assertThat(events.due(10)).isEmpty();
    }

    @Test
    void diagnosticsFindTheSameBoundedMetadataByTaskAndSubmission() throws Exception {
        assertThat(diagnostics.snapshot()).containsEntry("expiredLeases", 0L);
        assertThat(diagnostics.task("101")).containsEntry("status", "NOT_FOUND");
        apply(command(UUID.randomUUID().toString(), 100)).andExpect(status().isOk());
        var taskId = database.queryForObject("SELECT id FROM oj_judge_task WHERE submission_id=101", String.class);
        database.update("""
                INSERT INTO oj_judge_execution_audit(task_id, evaluation_round, attempt, event_type, reason, created_at)
                VALUES (?, 4, 1, 'CLAIMED', 'private reason', CURRENT_TIMESTAMP(6))
                """, taskId);
        var detail = diagnostics.task(taskId);
        assertThat(detail).containsEntry("status", "FOUND").isEqualTo(diagnostics.task("101"));
        assertThat(JSON.writeValueAsString(detail)).contains("CLAIMED", "lease_owner", "evaluation_round")
                .doesNotContain("private reason", "fixture-source", "source_code");
        assertThat(JSON.writeValueAsString(diagnostics.snapshot())).contains("waitingDispatch", "oldestCreatedAt");
        assertThat(diagnostics.task("9".repeat(40))).containsEntry("status", "NOT_FOUND");
    }

    @Test
    void failedPreparationRollsBackTheWholeBatchIncludingEventsAndLeavesTheCommandReusable() throws Exception {
        database.execute("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,
                    contest_id,rejudge_round,created_at)
                VALUES(102,12,7,'a-plus-b','CPP17','fixture-source','FINISHED','ACCEPTED',3,0,'2026-10-24 12:00:00')
                """);
        var payload = JSON.writeValueAsString(command(UUID.randomUUID().toString(), 100));
        var path = "/internal/v1/submissions/evaluation-changes/prepare";
        database.execute("ALTER TABLE oj_leaderboard_event ADD CONSTRAINT reject_second CHECK (sequence_no < 2)");
        try {
            request(path, payload).andExpect(status().is5xxServerError());
        } finally {
            database.execute("ALTER TABLE oj_leaderboard_event DROP CONSTRAINT reject_second");
        }
        for (var table : List.of("oj_submission_evaluation_change", "oj_submission_evaluation_member",
                "oj_leaderboard_event", "oj_leaderboard_stream")) {
            assertThat(database.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)).isZero();
        }
        assertThat(database.queryForList("SELECT rejudge_round FROM oj_submission ORDER BY id", Long.class))
                .containsExactly(3L, 0L);
        request(path, payload).andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("PREPARED"))
                .andExpect(jsonPath("$.data.total").value(2));
    }

    @Test
    void coordinatedPrepareIncludesQueuedRunningAndTrialRows() throws Exception {
        database.execute("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,
                contest_id,rejudge_round,evaluation_version,evaluation_scoring_policy,evaluation_problem_score,test_submission,created_at)
                VALUES(102,12,7,'a-plus-b','CPP17','fixture-source','QUEUED','PENDING',3,0,
                'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb','ICPC_V1',100,false,'2026-10-24 12:00:00'),
                (103,13,7,'a-plus-b','CPP17','fixture-source','RUNNING','PENDING',3,2,
                'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb','ICPC_V1',100,true,'2026-10-24 12:00:00')
                """);
        var command=command(UUID.randomUUID().toString(),100);
        request("/internal/v1/submissions/evaluation-changes/prepare",JSON.writeValueAsString(command))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("PREPARED"));
        request("/internal/v1/submissions/facts/summaries","{\"submissionIds\":[101,102,103]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.found[0].evaluationRound").value(4))
                .andExpect(jsonPath("$.data.found[1].evaluationRound").value(1))
                .andExpect(jsonPath("$.data.found[2].evaluationRound").value(3))
                .andExpect(jsonPath("$.data.found[*].status",org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("WAITING_REJUDGE"))))
                .andExpect(jsonPath("$.data.found[*].evaluationPending",org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is(true))));
    }

    @Test
    void committingPreparedRoundsDrainsDurablyWithinCapacityAndNeverRebumpsOnReplay() throws Exception {
        database.execute("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,contest_id,rejudge_round,created_at)
                VALUES(102,12,7,'a-plus-b','CPP17','fixture-source','FINISHED','ACCEPTED',3,0,'2026-10-24 12:00:00')
                """);
        var command=command(UUID.randomUUID().toString(),100);
        String body=JSON.writeValueAsString(command);
        request("/internal/v1/submissions/evaluation-changes/prepare",body)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("PREPARED"));
        request("/internal/v1/submissions/evaluation-changes/commit",body)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("COMMITTED"))
                .andExpect(jsonPath("$.data.total").value(2)).andExpect(jsonPath("$.data.pending").value(2));
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].status").value("WAITING_DISPATCH"));
        request("/internal/v1/submissions/facts/summaries","{\"submissionIds\":[102]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].status").value("WAITING_REJUDGE"));
        database.execute("UPDATE oj_submission SET status='FINISHED',verdict='ACCEPTED' WHERE id=101");
        request("/internal/v1/submissions/evaluation-changes/commit",body)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.completed").value(1));
        request("/internal/v1/submissions/facts/summaries","{\"submissionIds\":[101,102]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(4))
                .andExpect(jsonPath("$.data.found[1].evaluationRound").value(1))
                .andExpect(jsonPath("$.data.found[1].status").value("WAITING_DISPATCH"));
    }

    @Test
    void legacyHandoffsCannotOverwriteACoordinatedVersion() throws Exception {
        var command=command(UUID.randomUUID().toString(),100);
        String body=JSON.writeValueAsString(command);
        request("/internal/v1/submissions/evaluation-changes/prepare",body).andExpect(status().isOk());
        request("/internal/v1/submissions/evaluation-changes/commit",body).andExpect(status().isOk());
        database.execute("UPDATE oj_submission SET status='FINISHED',verdict='ACCEPTED' WHERE id=101");
        apply(new RejudgeTerminalCommand(UUID.randomUUID().toString(),3L,7L,OLDER_EVALUATION.evaluationVersion(),ContestScoringMode.ICPC,100,999L))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("SUPERSEDED"));
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(4));
    }

    @Test
    void staleCommitsCannotActivateRowsReservedForANewerVersionAndSequenceReuseIsRejected() throws Exception {
        var first=new com.example.pojo.submission.EvaluationChangeCommand(UUID.randomUUID().toString(),3L,7L,
                OLDER_EVALUATION.evaluationVersion(),ContestScoringMode.ICPC,100,10);
        var second=new com.example.pojo.submission.EvaluationChangeCommand(UUID.randomUUID().toString(),3L,7L,
                EVALUATION.evaluationVersion(),ContestScoringMode.ICPC,100,11);
        String firstBody=JSON.writeValueAsString(first),secondBody=JSON.writeValueAsString(second);
        request("/internal/v1/submissions/evaluation-changes/prepare",firstBody).andExpect(status().isOk());
        request("/internal/v1/submissions/evaluation-changes/commit",firstBody).andExpect(status().isOk());
        request("/internal/v1/submissions/evaluation-changes/prepare",secondBody).andExpect(status().isOk());
        request("/internal/v1/submissions/evaluation-changes/commit",firstBody).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("SUPERSEDED"));
        request("/internal/v1/submissions/evaluation-changes/prepare",firstBody).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("SUPERSEDED"));
        var collision=new com.example.pojo.submission.EvaluationChangeCommand(UUID.randomUUID().toString(),3L,7L,
                EVALUATION.evaluationVersion(),ContestScoringMode.ICPC,100,11);
        request("/internal/v1/submissions/evaluation-changes/prepare",JSON.writeValueAsString(collision)).andExpect(status().isConflict());
        var premature=new com.example.pojo.submission.EvaluationChangeCommand(UUID.randomUUID().toString(),3L,7L,
                EVALUATION.evaluationVersion(),ContestScoringMode.ICPC,100,12);
        request("/internal/v1/submissions/evaluation-changes/prepare",JSON.writeValueAsString(premature)).andExpect(status().isConflict());
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(5))
                .andExpect(jsonPath("$.data.found[0].status").value("WAITING_REJUDGE"));
    }

    @Test
    void committedBacklogsDrainThroughTheSubmissionRecoveryTickWithoutAnotherSourceCall() throws Exception {
        database.execute("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,contest_id,rejudge_round,created_at)
                VALUES(102,12,7,'a-plus-b','CPP17','fixture-source','FINISHED','ACCEPTED',3,0,'2026-10-24 12:00:00')
                """);
        String command=JSON.writeValueAsString(command(UUID.randomUUID().toString(),100));
        request("/internal/v1/submissions/evaluation-changes/prepare",command).andExpect(status().isOk());
        request("/internal/v1/submissions/evaluation-changes/commit",command).andExpect(status().isOk());
        database.execute("UPDATE oj_submission SET status='FINISHED',verdict='ACCEPTED' WHERE id=101");
        recovery.activateDue();
        request("/internal/v1/submissions/facts/summaries","{\"submissionIds\":[102]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].status").value("WAITING_DISPATCH"))
                .andExpect(jsonPath("$.data.found[0].evaluationRound").value(1));
        request("/internal/v1/submissions/evaluation-changes/status",command).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2)).andExpect(jsonPath("$.data.completed").value(1))
                .andExpect(jsonPath("$.data.pending").value(1));
    }

    @Test
    void replayAfterCompletionDoesNotCreateAnotherRoundAndPayloadReuseIsRejected() throws Exception {
        var request=command(UUID.randomUUID().toString(),100);
        apply(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("APPLIED"));
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(4))
                .andExpect(jsonPath("$.data.found[0].evaluationVersion").doesNotExist())
                .andExpect(jsonPath("$.data.found[0].evaluationPending").value(true));
        database.execute("UPDATE oj_submission SET status='FINISHED',verdict='ACCEPTED' WHERE id=101");
        apply(request).andExpect(status().isOk());
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(4));
        apply(command(request.requestId(),200)).andExpect(status().isConflict());
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(4));
    }

    @Test
    void capacityWaitPreservesRowsAndSameIdCanResume() throws Exception {
        database.execute("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,rejudge_round,created_at)
                VALUES(202,12,8,'other','CPP17','fixture-source','QUEUED','PENDING',0,'2026-10-24 12:00:00')
                """);
        var request=command(UUID.randomUUID().toString(),100);
        apply(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("PENDING"));
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(3))
                .andExpect(jsonPath("$.data.found[0].status").value("FINISHED"));
        database.execute("DELETE FROM oj_submission WHERE id=202");
        apply(request).andExpect(status().isOk());
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(4));
    }

    @Test
    void moreHistoricalRowsThanPendingCapacityCanProgressInBatches() throws Exception {
        database.execute("""
                INSERT INTO oj_submission(id,user_id,problem_id,problem_key,language,source_code,status,verdict,contest_id,rejudge_round,created_at)
                VALUES(102,12,7,'a-plus-b','CPP17','fixture-source','FINISHED','ACCEPTED',3,0,'2026-10-24 12:00:00')
                """);
        var request=command(UUID.randomUUID().toString(),100);
        apply(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("PENDING"));
        database.execute("UPDATE oj_submission SET status='FINISHED',verdict='ACCEPTED' WHERE id=101");
        apply(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.outcome").value("APPLIED"));
    }

    @Test
    void slowProblemOwnerDoesNotHoldTheOnlyDatabaseConnection() throws Exception {
        ownerEntered=new java.util.concurrent.CountDownLatch(1);
        ownerRelease=new java.util.concurrent.CountDownLatch(1);
        blockOwner=true;
        try(var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var first=pool.submit(() -> apply(command(UUID.randomUUID().toString(),100)).andExpect(status().isOk()));
            try {
                org.assertj.core.api.Assertions.assertThat(ownerEntered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                summary().andExpect(status().isOk());
            } finally { ownerRelease.countDown(); }
            first.get(4,java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @Test
    void anOlderChangeCannotRebindACompletedNewerEvaluation() throws Exception {
        var newest=new RejudgeTerminalCommand(UUID.randomUUID().toString(),3L,7L,EVALUATION.evaluationVersion(),ContestScoringMode.ICPC,100,2L);
        apply(newest).andExpect(status().isOk());
        database.execute("UPDATE oj_submission SET status='FINISHED',verdict='ACCEPTED' WHERE id=101");
        var older=new RejudgeTerminalCommand(UUID.randomUUID().toString(),3L,7L,OLDER_EVALUATION.evaluationVersion(),ContestScoringMode.ICPC,100,1L);
        apply(older).andExpect(status().isOk());
        summary().andExpect(status().isOk()).andExpect(jsonPath("$.data.found[0].evaluationRound").value(4));
    }

    private RejudgeTerminalCommand command(String id,int score) {
        return new RejudgeTerminalCommand(id,3L,7L,EVALUATION.evaluationVersion(),ContestScoringMode.ICPC,score,1L);
    }

    private ResultActions apply(RejudgeTerminalCommand command) throws Exception {
        return request("/internal/v1/submissions/rejudges",JSON.writeValueAsString(command));
    }

    private ResultActions summary() throws Exception {
        return request("/internal/v1/submissions/facts/summaries","{\"submissionIds\":[101]}");
    }

    private ResultActions request(String path,String body) throws Exception {
        return client.perform(post(path).header("X-Internal-Caller","oj-core").header("X-Internal-Token","fixture-core-token")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static ProblemEvaluationVO evaluation() {
        return evaluation("1 2","3");
    }

    private static ProblemEvaluationVO evaluation(String input,String output) {
        try {
            var facts=new ProblemFactsVO(7L,"a-plus-b",false,"PUBLISHED",List.of(Language.CPP17),true);
            var data=new ProblemEvaluationDataVO(1,facts,1000,256,ProblemEvaluationDataVO.COMPARISON_POLICY,
                    List.of(new ProblemEvaluationDataVO.ReferenceVersion(1L,"CPP17",1)),
                    List.of(new ProblemEvaluationDataVO.Case(1,input,output,false)));
            String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(data)));
            return new ProblemEvaluationVO(hash,LocalDateTime.of(2026,10,24,12,0),data);
        } catch (Exception error) { throw new ExceptionInInitializerError(error); }
    }

    private static HttpServer owner() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                if(blockOwner) {
                    ownerEntered.countDown();
                    try { ownerRelease.await(3,java.util.concurrent.TimeUnit.SECONDS); }
                    catch(InterruptedException error) { Thread.currentThread().interrupt(); }
                }
                var value=exchange.getRequestURI().getPath().endsWith(OLDER_EVALUATION.evaluationVersion()) ? OLDER_EVALUATION : EVALUATION;
                byte[] bytes=JSON.writeValueAsBytes(Map.of("code",200,"data",value));
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,bytes.length);
                try(var output=exchange.getResponseBody()) { output.write(bytes); }
            });
            server.start(); return server;
        } catch (java.io.IOException error) { throw new ExceptionInInitializerError(error); }
    }
}
