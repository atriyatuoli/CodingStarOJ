package com.example.coach;

import com.example.coach.client.AssignmentAccess;
import com.example.coach.client.CoachRemote;
import com.example.coach.config.CoachSettings;
import com.example.coach.dispatch.CoachDispatch;
import com.example.coach.mapper.CoachExecutionMapper;
import com.example.coach.mapper.CoachSessionMapper;
import com.example.coach.mapper.CoachTaskMapper;
import com.example.coach.service.CoachSessionService;
import com.example.coach.service.impl.CoachSessionServiceImpl;
import com.example.common.exception.BusinessException;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.enums.CoachSessionAction;
import com.example.pojo.enums.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoachSessionTests {
    final long intentTime = System.currentTimeMillis();
    final java.util.Map<String,String> intentIds = new java.util.HashMap<>();
    private String intent(String name) {
        return intentIds.computeIfAbsent(name, ignored -> intentTime + "_" + java.util.UUID.randomUUID());
    }

    final CurrentUser alice = new CurrentUser(1L, "alice", "", UserRole.STUDENT);
    final CoachRemote remote = mock(CoachRemote.class);
    final UserIdentityDirectory users = mock(UserIdentityDirectory.class);
    final CoachSettings settings = new CoachSettings();
    final org.springframework.jdbc.core.JdbcTemplate jdbc = CoachTestDatabase.jdbc();
    final CoachSessionMapper sessionMapper = CoachTestDatabase.mapper(jdbc, CoachSessionMapper.class);
    final CoachTaskMapper tasks = CoachTestDatabase.mapper(jdbc, CoachTaskMapper.class);
    final CoachExecutionMapper executions = CoachTestDatabase.mapper(jdbc, CoachExecutionMapper.class);
    final AssignmentAccess assignments = mock(AssignmentAccess.class);
    final CoachSessionService sessions = service(Clock.systemUTC());

    private CoachSessionService service(Clock clock) {
        return new CoachSessionServiceImpl(sessionMapper, tasks, executions,
                new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())),
                assignments, remote, users, settings, clock);
    }

    CoachSessionTests() {
        settings.setEnabled(true);
        settings.setProviderDisclosure("Example model · no provider retention");
        when(users.findIdentity(1L)).thenReturn(alice);
        when(remote.submission(10,1)).thenReturn(new CoachRemote.Submission(1,7,"v1","source","CPP"));
        when(remote.statement(7,1)).thenReturn(new CoachRemote.Statement("public",null));
    }

    @Test
    void recoveryRetainsUnconfirmedReservationAndRejectsLateDelivery() throws Exception {
        var accepted = sessions.create(alice, 10, true, intent("lost"), settings.getProviderDisclosure());
        var relay = new CoachDispatch(tasks);
        relay.received(accepted.taskId());
        var restarted = service(Clock.offset(Clock.systemUTC(), java.time.Duration.ofMinutes(6)));
        when(remote.step(any(),any())).thenAnswer(invocation -> {
            restarted.maintain();
            return new CoachRemote.Reply("late", null);
        });
        assertThat(sessions.processOne()).isTrue();
        relay.received(accepted.taskId());
        assertThat(restarted.processOne()).isFalse();
        assertThat(restarted.read(alice,accepted.id()).status()).isEqualTo("FAILED");
        verify(remote,times(1)).step(any(),any());
        var sql = new org.springframework.core.io.ClassPathResource("coach-replay.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var event = jdbc.queryForList(sql).getFirst();
        assertThat(event.get("reason")).isEqualTo("UNCERTAIN");
        assertThat(event.get("reserved_micro")).isEqualTo(0L);
        assertThat(event.get("actual_micro")).isNull();
    }

    @Test
    void subscriptionUsageIsNotSettledAsFree() {
        when(remote.step(any(),any())).thenReturn(new CoachRemote.Reply("check", null,
                new CoachRemote.Usage("fixture", 120L, 15L, true, true)));
        var accepted = sessions.create(alice, 10, true, intent("cloud"), settings.getProviderDisclosure());
        deliver();
        var event = jdbc.queryForMap("SELECT * FROM oj_coach_execution WHERE task_id=?", accepted.taskId());
        assertThat(event.get("basis")).isEqualTo("OLLAMA_CLOUD");
        assertThat(event.get("actual_micro")).isNull();
        assertThat(event.get("input_tokens")).isEqualTo(120L);
    }

    @Test
    void duplicateHintsAndRepeatedRunDoNotInflateReplay() throws Exception {
        when(remote.step(any(),any())).thenReturn(new CoachRemote.Reply("check", null,
                new CoachRemote.Usage("fixture", 120L, 15L, true, false)));
        var id = sessions.create(alice, 10, true, intent("valid"), settings.getProviderDisclosure()).id();
        deliver();
        sessions.action(alice,id,CoachSessionAction.HINT,"more",null);
        deliver();
        String candidate = example(id,"one","1");
        var run = sessions.action(alice,id,CoachSessionAction.RUN,"confirmed",candidate);
        when(remote.verify(run.taskId(),7,10,1,"1")).thenReturn(new CoachRemote.Verify("1","2",true,"different"));
        deliver();
        assertThat(sessions.action(alice,id,CoachSessionAction.RUN,"repeat",candidate)).isEqualTo(run);
        deliver();
        verify(remote,times(1)).verify(anyString(),anyLong(),anyLong(),anyLong(),anyString());
        var sql = new org.springframework.core.io.ClassPathResource("coach-replay.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var events = jdbc.queryForList(sql);
        assertThat(events).hasSize(4);
        assertThat(events).extracting(e -> e.get("effective")).containsExactlyInAnyOrder(1,0,0,0);
        assertThat(events).extracting(e -> e.get("input_tokens")).containsExactlyInAnyOrder(120L,120L,null,null);
        assertThat(events).extracting(e -> e.get("actual_micro")).containsOnly(0L);
    }

    @Test
    void consentRequiresConfiguredProviderDisclosureAndChangesRequireNewConsent() {
        settings.setProviderDisclosure("");
        assertThat(sessions.eligibility(alice,10).available()).isFalse();
        assertThatThrownBy(() -> sessions.create(alice, 10, true, intent("one"), settings.getProviderDisclosure())).isInstanceOf(BusinessException.class);
        settings.setProviderDisclosure("First provider");
        var id = sessions.create(alice, 10, true, intent("one"), settings.getProviderDisclosure()).id();
        assertThat(sessions.eligibility(alice,10).providerDisclosure()).isEqualTo("First provider");
        settings.setProviderDisclosure("Changed provider");
        assertThat(sessions.eligibility(alice,10).available()).isFalse();
        assertThatThrownBy(() -> sessions.read(alice,id)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> sessions.create(alice, 10, true, intent("one"), "Changed provider"))
                .isInstanceOf(BusinessException.class);
        sessions.delete(alice,id);
        assertThatThrownBy(() -> sessions.create(alice, 10, true, intent("stale"), "First provider"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> sessions.create(alice, 10, true, intent("missing"), null))
                .isInstanceOf(BusinessException.class);
        assertThat(sessions.create(alice, 10, true, intent("again"), settings.getProviderDisclosure()).id()).isNotEqualTo(id);
    }

    @Test
    void acknowledgedCreateKeysStayBoundAfterDeletionAndExpiry() {
        String disclosure = settings.getProviderDisclosure();
        assertThatThrownBy(() -> sessions.create(alice, 10, true, "legacy", disclosure)).isInstanceOf(BusinessException.class);
        var first = sessions.create(alice, 10, true, intent("first"), disclosure);
        assertThat(sessions.create(alice, 10, true, intent("second-tab"), disclosure)).isEqualTo(first);
        sessions.delete(alice, first.id());
        var newer = sessions.create(alice, 10, true, intent("new-consent"), disclosure);
        assertThat(newer.id()).isNotEqualTo(first.id());
        for (String old : java.util.List.of("first", "second-tab")) {
            assertThatThrownBy(() -> sessions.create(alice, 10, true, intent(old), disclosure))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("已结束");
        }
        var afterExpiry = service(Clock.offset(Clock.systemUTC(), java.time.Duration.ofDays(8)));
        afterExpiry.maintain();
        assertThatThrownBy(() -> afterExpiry.create(alice, 10, true, intent("new-consent"), disclosure))
                .isInstanceOf(BusinessException.class).hasMessageContaining("过期");
    }

    @Test
    void forecastBelongsToOneOwnerAndCandidateAndNeverRunsCode() {
        var id = ready();
        String candidate = example(id,"one","1");
        var bob = new CurrentUser(2L,"bob","",UserRole.STUDENT);
        assertThatThrownBy(() -> sessions.predict(bob,id,candidate,"2")).isInstanceOf(BusinessException.class);
        sessions.predict(alice,id,candidate,"2");
        sessions.predict(alice,id,candidate,"2");
        assertThat(sessions.read(alice,id).prediction()).isEqualTo("2");
        assertThat(sessions.processOne()).isFalse();
        verify(remote,never()).verify(anyString(),anyLong(),anyLong(),anyLong(),anyString());
        String next = example(id,"two","3");
        assertThat(sessions.read(alice,id).prediction()).isNull();
        assertThatThrownBy(() -> sessions.predict(alice,id,candidate,"3")).isInstanceOf(BusinessException.class);
        sessions.predict(alice,id,next,"");
        assertThat(sessions.read(alice,id).prediction()).isEmpty();
        sessions.delete(alice,id);
        assertThatThrownBy(() -> sessions.predict(alice,id,next,"2")).isInstanceOf(BusinessException.class);
    }

    @Test
    void twoMatchingOutputsStillNeedAnIndependentChallenge() {
        when(remote.statement(7,1)).thenReturn(new CoachRemote.Statement("distance","v1"));
        var id = ready();
        String[] inputs = {"4\n1 1 2 1","6\n1 2 2 1 2 1","6\n1 2 1 1 2 1"};
        for (int i = 0; i < 3; i++) {
            String candidate = example(id,"example"+i,"fallback");
            assertThat(sessions.read(alice,id).candidateInput()).isEqualTo(inputs[i]);
            assertThatThrownBy(() -> sessions.action(alice,id,CoachSessionAction.EXAMPLE,"skip",null))
                    .hasMessageContaining("运行");
            String expected = i == 1 ? "2" : "1";
            sessions.predict(alice,id,candidate,expected);
            var run = sessions.action(alice,id,CoachSessionAction.RUN,"run"+i,candidate);
            when(remote.verify(run.taskId(),7,10,1,inputs[i])).thenReturn(
                    new CoachRemote.Verify(i == 0 ? "1" : "2", expected, i == 2, "done"));
            deliver();
            assertThat(sessions.read(alice,id).message()).contains(
                    new String[]{"不能确认掌握","首尾","核对实现"}[i]);
        }
        assertThat(sessions.read(alice,id).message()).contains("中间","修正");
        verify(remote,never()).step(any(),any());
        when(remote.step(any(),any())).thenThrow(new IllegalStateException("lost"));
        sessions.action(alice,id,CoachSessionAction.EXPLAIN,"explain",null);
        deliver();
        var view = sessions.read(alice,id);
        assertThat(view.actualOutput()).isEqualTo("2");
        assertThat(view.expectedOutput()).isEqualTo("1");
        assertThat(view.verified()).isTrue();
        var restarted = service(Clock.offset(Clock.systemUTC(), java.time.Duration.ofMinutes(6)));
        doAnswer(call -> {
            restarted.maintain();
            return new CoachRemote.Reply("late",null);
        }).when(remote).step(any(),any());
        sessions.action(alice,id,CoachSessionAction.HINT,"deadline",null);
        deliver();
        var expired = sessions.read(alice,id);
        assertThat(expired.status()).isEqualTo("FAILED");
        assertThat(expired.verified()).isTrue();
        assertThat(expired.actualOutput()).isEqualTo("2");
        assertThat(expired.expectedOutput()).isEqualTo("1");
        reset(remote);
        when(remote.submission(10,1)).thenReturn(new CoachRemote.Submission(1,7,"v1","source","CPP"));
        when(remote.statement(7,1)).thenReturn(new CoachRemote.Statement("distance","v2"));
        assertThat(example(id,"fallback","other")).isNotNull();
        assertThat(sessions.read(alice,id).candidateInput()).isEqualTo("other");
    }

    @Test
    void evenAnUncertainRunClosesThePredictionAndCannotBeRepeated() {
        var id = ready();
        String candidate = example(id,"one","1");
        sessions.predict(alice,id,candidate,"2");
        var run = sessions.action(alice,id,CoachSessionAction.RUN,"confirmed",candidate);
        when(remote.verify(run.taskId(),7,10,1,"1")).thenThrow(new IllegalStateException("lost"));
        deliver();
        assertThat(sessions.action(alice,id,CoachSessionAction.RUN,"retry",candidate)).isEqualTo(run);
        assertThatThrownBy(() -> sessions.predict(alice,id,candidate,"3")).isInstanceOf(BusinessException.class);
        assertThat(sessions.read(alice,id).runRequested()).isTrue();
    }

    private String ready() {
        var id = sessions.create(alice, 10, true, intent("create"), settings.getProviderDisclosure()).id();
        when(remote.step(any(),any())).thenReturn(new CoachRemote.Reply("检查边界",null));
        deliver();
        return id;
    }

    private void deliver() {
        var dispatch = new CoachDispatch(tasks);
        dispatch.pending().forEach(dispatch::received);
        sessions.processOne();
    }

    @Test
    void afterUnverifiedOutputNextExampleCanUsePublicInputButStillNeedsConfirmation() {
        String id = ready();
        when(remote.statement(7,1)).thenReturn(new CoachRemote.Statement(
                "题面\n样例输入\n3\n4 6 4\n\n样例输出\n2\n", null));
        String original = example(id, "first", "2\n4 6\n");
        var run = sessions.action(alice,id,CoachSessionAction.RUN,"check",original);
        when(remote.verify(run.taskId(),7,10,1,"2\n4 6\n"))
                .thenReturn(new CoachRemote.Verify("2",null,false,"未核验"));
        deliver();
        clearInvocations(remote);
        sessions.action(alice,id,CoachSessionAction.EXAMPLE,"second",null);
        deliver();
        var preview = sessions.read(alice,id);
        assertThat(preview.candidateInput()).isEqualTo("3\n4 6 4\n");
        assertThat(preview.candidateId()).isNotEqualTo(original);
        assertThat(preview.verified()).isFalse();
        assertThat(preview.actualOutput()).isNull();
        assertThat(preview.expectedOutput()).isNull();
        verify(remote,never()).step(any(),any());
        verify(remote,never()).verify(anyString(),anyLong(),anyLong(),anyLong(),anyString());
    }

    @Test
    void aReplacedCandidateCannotRunAndInsufficientEvidenceClearsPriorResults() {
        var id = ready();
        String stale = example(id,"a","1");
        String current = example(id,"b","2");
        assertThatThrownBy(() -> sessions.action(alice,id,CoachSessionAction.RUN,"run",stale))
                .isInstanceOf(BusinessException.class);
        var acceptedRun = sessions.action(alice,id,CoachSessionAction.RUN,"run",current);
        when(remote.verify(acceptedRun.taskId(),7,10,1,"2")).thenReturn(new CoachRemote.Verify("1","2",true,"输出不同"));
        deliver();
        assertThat(sessions.read(alice,id).verified()).isTrue();
        assertThat(example(id,"none",null)).isNull();
        var observation = jdbc.queryForMap("SELECT run_outcome,execution_ms FROM oj_coach_task_metric WHERE task_id=?", acceptedRun.taskId());
        assertThat(observation.get("RUN_OUTCOME")).isEqualTo("verified_counterexample");
        assertThat((Long) observation.get("EXECUTION_MS")).isNotNegative();
        assertThat(sessions.read(alice,id).expectedOutput()).isNull();
        assertThat(sessions.read(alice,id).verified()).isFalse();
        assertThatThrownBy(() -> sessions.action(alice,id,CoachSessionAction.EXPLAIN,"explain",null))
                .isInstanceOf(BusinessException.class);
        verify(remote,times(1)).verify(anyString(),anyLong(),anyLong(),anyLong(),anyString());
    }

    @Test
    void onlyALiveBoundRunCanObtainPermissionAndPolicyChangesTakeEffectDuringDispatch() {
        var id = ready();
        var candidate = example(id,"example","2");
        var task = sessions.action(alice,id,CoachSessionAction.RUN,"run",candidate);
        var taskId = java.util.UUID.fromString(task.taskId());
        assertThatThrownBy(() -> sessions.permission(taskId)).isInstanceOf(BusinessException.class);
        when(remote.verify(task.taskId(),7,10,1,"2")).thenAnswer(call -> {
            var proof = sessions.permission(taskId);
            assertThat(proof.taskId()).isEqualTo(taskId);
            assertThat(proof.userId()).isEqualTo(1);
            assertThat(proof.problemId()).isEqualTo(7);
            assertThat(proof.submissionId()).isEqualTo(10);
            assertThat(proof.evaluationVersion()).isEqualTo("v1");
            assertThat(proof.inputDigest()).isEqualTo("d4735e3a265e16eee03f59718b9b5d03019c07d8b6c51f90da3a666eec13ab35");
            settings.setProviderDisclosure("changed");
            assertThatThrownBy(() -> sessions.permission(taskId)).isInstanceOf(BusinessException.class);
            settings.setProviderDisclosure("Example model · no provider retention");
            var now = java.time.Instant.now();
            when(assignments.restricted(1, 7)).thenReturn(true);
            assertThatThrownBy(() -> sessions.permission(taskId)).isInstanceOf(BusinessException.class);
            when(assignments.restricted(1, 7)).thenReturn(false);
            var expired = service(Clock.fixed(now.plusSeconds(301),java.time.ZoneOffset.UTC));
            assertThatThrownBy(() -> expired.permission(taskId)).isInstanceOf(BusinessException.class);
            // Consent can be withdrawn before the remote assignment check returns.
            when(assignments.restricted(1, 7)).thenAnswer(check -> {
                sessions.delete(alice, id);
                return false;
            }).thenReturn(false);
            assertThatThrownBy(() -> sessions.permission(taskId)).as("withdrawn during lookup").isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> sessions.permission(taskId)).as("already withdrawn").isInstanceOf(BusinessException.class);
            throw new BusinessException(403,"withdrawn");
        });
        deliver();
        verify(remote).verify(task.taskId(),7,10,1,"2");
        assertThat(sessions.eligibility(alice,10).sessionId()).isNull();
    }

    private String example(String session,String key,String input) {
        sessions.action(alice,session,CoachSessionAction.EXAMPLE,key,null);
        when(remote.step(any(),any())).thenReturn(new CoachRemote.Reply("请检查输入",input));
        deliver();
        return sessions.read(alice,session).candidateId();
    }

    @Test
    void blockedSessionCanOnlyBeDeletedByOwnerAndRunningWorkCannotRestoreIt() {
        var id = ready();
        sessions.action(alice,id,CoachSessionAction.HINT,"hint",null);
        when(remote.step(any(),any())).thenAnswer(call -> {
            settings.setEnabled(false);
            assertThat(sessions.eligibility(alice,10).sessionId()).isEqualTo(id);
            assertThatThrownBy(() -> sessions.read(alice,id)).isInstanceOf(BusinessException.class);
            sessions.delete(new CurrentUser(9L,"other","",UserRole.STUDENT),id);
            assertThat(sessions.eligibility(alice,10).sessionId()).isEqualTo(id);
            sessions.delete(alice,id);
            return new CoachRemote.Reply("late",null);
        });
        deliver();
        settings.setEnabled(true);
        assertThat(sessions.eligibility(alice,10).sessionId()).isNull();
        assertThatThrownBy(() -> sessions.read(alice,id)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> sessions.create(alice, 10, true, intent("create"), settings.getProviderDisclosure())).isInstanceOf(BusinessException.class);
    }

    @Test
    void restrictionsTakingEffectDuringGenerationSuppressDeliveryAndBlockOldLinks() {
        var id = ready();
        sessions.action(alice,id,CoachSessionAction.HINT,"hint",null);
        when(remote.step(any(),any())).thenAnswer(call -> {
            when(assignments.restricted(1, 7)).thenReturn(true);
            return new CoachRemote.Reply("restricted",null);
        });
        deliver();
        assertThat(sessions.eligibility(alice,10).available()).isFalse();
        assertThatThrownBy(() -> sessions.read(alice,id)).isInstanceOf(BusinessException.class);
        when(assignments.restricted(1, 7)).thenReturn(false);
        assertThat(sessions.read(alice,id).status()).isEqualTo("FAILED");
        assertThat(sessions.read(alice,id).message()).doesNotContain("restricted");
    }

    @Test
    void dailyQuotaSurvivesDeletionAndLegacySubmissionsAllowSelfTest() {
        settings.setDailyUserLimit(1);
        when(remote.submission(10,1)).thenReturn(new CoachRemote.Submission(1,7,null,"legacy","CPP"));
        String id = ready();
        sessions.delete(alice,id);
        assertThatThrownBy(() -> sessions.create(alice, 10, true, intent("new"), settings.getProviderDisclosure())).isInstanceOf(BusinessException.class)
                .hasMessageContaining("上限");
    }

    @Test
    void rejectedAdmissionRollsBackBothCreationReceiptAndSession() {
        settings.setDailyUserLimit(0);
        String request = intent("retry");
        assertThatThrownBy(() -> sessions.create(alice, 10, true, request, settings.getProviderDisclosure()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("上限");
        assertThat(sessions.eligibility(alice, 10).sessionId()).isNull();
        assertThat(tasks.pendingIds()).isEmpty();
        settings.setDailyUserLimit(1);
        var accepted = sessions.create(alice, 10, true, request, settings.getProviderDisclosure());
        assertThat(tasks.pendingIds()).containsExactly(accepted.taskId());
    }

    @Test
    void assignmentServiceOutageBeforeDispatchFailsClosedAndStillAllowsDeletion() {
        var accepted = sessions.create(alice, 10, true, intent("unknown"), settings.getProviderDisclosure());
        when(assignments.restricted(1, 7)).thenThrow(new BusinessException(503, "作业服务暂不可用"));
        deliver();
        verify(remote, never()).step(any(), any());
        assertThat(sessions.eligibility(alice, 10).available()).isFalse();
        assertThatThrownBy(() -> sessions.read(alice, accepted.id())).isInstanceOf(BusinessException.class);
        sessions.delete(alice, accepted.id());
        assertThat(sessions.eligibility(alice, 10).sessionId()).isNull();
    }

    @Test
    void sevenDayExpiryIsEnforcedBeforeTheCleanupJobRuns() {
        var now = java.time.Instant.now();
        var first = service(Clock.fixed(now,java.time.ZoneOffset.UTC));
        var expired = service(Clock.fixed(now.plus(java.time.Duration.ofDays(7)),java.time.ZoneOffset.UTC));
        var id = first.create(alice, 10, true, intent("one"), settings.getProviderDisclosure()).id();
        assertThatThrownBy(() -> expired.read(alice,id)).isInstanceOf(BusinessException.class);
        expired.maintain();
        assertThat(first.eligibility(alice,10).sessionId()).isNull();
    }

    @Test
    void relayConfirmationAndRepeatedBrokerDeliveryCannotReplayModelCalls() {
        var id = sessions.create(alice, 10, true, intent("one"), settings.getProviderDisclosure()).id();
        var relay = new CoachDispatch(tasks);
        assertThat(sessions.processOne()).isFalse();
        String task = relay.pending().getFirst();
        assertThat(relay.pending()).containsExactly(task);
        relay.confirmed(task);
        assertThat(relay.pending()).isEmpty();
        assertThat(sessions.processOne()).isFalse();
        relay.received(task);
        when(remote.step(any(),any())).thenThrow(new BusinessException(504,"uncertain"));
        assertThat(sessions.processOne()).isTrue();
        relay.received(task);
        assertThat(sessions.processOne()).isFalse();
        assertThat(sessions.read(alice,id).status()).isEqualTo("FAILED");
        verify(remote,times(1)).step(any(),any());
    }

    @Test
    void consentDebouncesDoubleClickAndPersistsOnePendingDiagnosis() {
        assertThatThrownBy(() -> sessions.create(alice, 10, false, intent("first"), settings.getProviderDisclosure())).isInstanceOf(BusinessException.class);
        var first = sessions.create(alice, 10, true, intent("first"), settings.getProviderDisclosure());
        assertThat(sessions.create(alice, 10, true, intent("again"), settings.getProviderDisclosure())).isEqualTo(first);
        assertThat(sessions.read(alice, first.id()).status()).isEqualTo("QUEUED");
        when(remote.step(any(),any())).thenReturn(new CoachRemote.Reply("检查输出边界", null));
        var relay = new CoachDispatch(tasks);
        relay.received(relay.pending().getFirst());
        sessions.processOne();
        sessions.processOne();
        assertThat(sessions.read(alice, first.id()).message()).isEqualTo("检查输出边界");
        verify(remote, times(1)).step(any(),any());
    }
}
