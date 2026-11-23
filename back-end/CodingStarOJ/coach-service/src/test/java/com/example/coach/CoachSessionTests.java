package com.example.coach;

import com.example.common.exception.BusinessException;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.enums.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoachSessionTests {
    final CurrentUser alice = new CurrentUser(1L, "alice", "", UserRole.STUDENT);
    final CoachRemote remote = mock(CoachRemote.class);
    final UserIdentityDirectory users = mock(UserIdentityDirectory.class);
    final CoachSettings settings = new CoachSettings();
    final org.springframework.jdbc.core.JdbcTemplate jdbc = CoachAssignmentTests.database();
    final CoachAssignments assignments = new CoachAssignments(jdbc,remote);
    final CoachSessions sessions = new CoachSessions(jdbc, new TransactionTemplate(
            new DataSourceTransactionManager(jdbc.getDataSource())), assignments, remote, users, settings, Clock.systemUTC());

    CoachSessionTests() {
        settings.setEnabled(true);
        settings.setProviderDisclosure("Example model · no provider retention");
        when(users.findIdentity(1L)).thenReturn(alice);
        when(remote.submission(10,1)).thenReturn(new CoachRemote.Submission(1,7,"v1","source","CPP"));
        when(remote.statement(7,1)).thenReturn("public");
    }

    @Test
    void consentRequiresConfiguredProviderDisclosureAndChangesRequireNewConsent() {
        settings.setProviderDisclosure("");
        assertThat(sessions.eligibility(alice,10).available()).isFalse();
        assertThatThrownBy(() -> sessions.create(alice,10,true,"one")).isInstanceOf(BusinessException.class);
        settings.setProviderDisclosure("First provider");
        var id = sessions.create(alice,10,true,"one").id();
        assertThat(sessions.eligibility(alice,10).providerDisclosure()).isEqualTo("First provider");
        settings.setProviderDisclosure("Changed provider");
        assertThat(sessions.eligibility(alice,10).available()).isFalse();
        assertThatThrownBy(() -> sessions.read(alice,id)).isInstanceOf(BusinessException.class);
        sessions.delete(alice,id);
        assertThat(sessions.create(alice,10,true,"again").id()).isNotEqualTo(id);
    }

    private String ready() {
        var id = sessions.create(alice,10,true,"create").id();
        when(remote.step(any(),any())).thenReturn(new CoachRemote.Reply("检查边界",null));
        deliver();
        return id;
    }

    private void deliver() {
        var dispatch = new CoachDispatch(jdbc);
        dispatch.pending().forEach(dispatch::received);
        sessions.processOne();
    }

    @Test
    void aReplacedCandidateCannotRunAndInsufficientEvidenceClearsPriorResults() {
        var id = ready();
        String stale = example(id,"a","1");
        String current = example(id,"b","2");
        assertThatThrownBy(() -> sessions.action(alice,id,CoachSessions.Action.RUN,"run",stale))
                .isInstanceOf(BusinessException.class);
        var task = sessions.action(alice,id,CoachSessions.Action.RUN,"run",current);
        when(remote.verify(task.taskId(),7,10,1,"2")).thenReturn(new CoachRemote.Verify("1","2",true,"输出不同"));
        deliver();
        assertThat(sessions.read(alice,id).verified()).isTrue();
        assertThat(example(id,"none",null)).isNull();
        assertThat(sessions.read(alice,id).expectedOutput()).isNull();
        assertThat(sessions.read(alice,id).verified()).isFalse();
        assertThatThrownBy(() -> sessions.action(alice,id,CoachSessions.Action.EXPLAIN,"explain",null))
                .isInstanceOf(BusinessException.class);
        verify(remote,times(1)).verify(anyString(),anyLong(),anyLong(),anyLong(),anyString());
    }

    @Test
    void onlyALiveBoundRunCanObtainPermissionAndPolicyChangesTakeEffectDuringDispatch() {
        var id = ready();
        var candidate = example(id,"example","2");
        var task = sessions.action(alice,id,CoachSessions.Action.RUN,"run",candidate);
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
            when(remote.students(anyList())).thenReturn(java.util.List.of(new CoachRemote.Student(1,"alice")));
            when(remote.problems(anyList())).thenReturn(java.util.List.of(7L));
            var restriction = assignments.create(100,new CoachAssignments.Edit("Quiz",java.util.List.of("alice"),
                    java.util.List.of(7L),now.minusSeconds(1),now.plusSeconds(60)));
            assertThatThrownBy(() -> sessions.permission(taskId)).isInstanceOf(BusinessException.class);
            assignments.delete(100,restriction.id());
            var expired = new CoachSessions(jdbc, new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())),
                    assignments, remote, users, settings, Clock.fixed(now.plusSeconds(301),java.time.ZoneOffset.UTC));
            assertThatThrownBy(() -> expired.permission(taskId)).isInstanceOf(BusinessException.class);
            sessions.delete(alice,id);
            assertThatThrownBy(() -> sessions.permission(taskId)).isInstanceOf(BusinessException.class);
            throw new BusinessException(403,"withdrawn");
        });
        deliver();
        verify(remote).verify(task.taskId(),7,10,1,"2");
        assertThat(sessions.eligibility(alice,10).sessionId()).isNull();
    }

    private String example(String session,String key,String input) {
        sessions.action(alice,session,CoachSessions.Action.EXAMPLE,key,null);
        when(remote.step(any(),any())).thenReturn(new CoachRemote.Reply("请检查输入",input));
        deliver();
        return sessions.read(alice,session).candidateId();
    }

    @Test
    void blockedSessionCanOnlyBeDeletedByOwnerAndRunningWorkCannotRestoreIt() {
        var id = ready();
        sessions.action(alice,id,CoachSessions.Action.HINT,"hint",null);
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
        assertThatThrownBy(() -> sessions.create(alice,10,true,"create")).isInstanceOf(BusinessException.class);
    }

    @Test
    void restrictionsTakingEffectDuringGenerationSuppressDeliveryAndBlockOldLinks() {
        var id = ready();
        sessions.action(alice,id,CoachSessions.Action.HINT,"hint",null);
        when(remote.step(any(),any())).thenAnswer(call -> {
            var now = java.time.Instant.now();
            when(remote.students(anyList())).thenReturn(java.util.List.of(new CoachRemote.Student(1,"alice")));
            when(remote.problems(anyList())).thenReturn(java.util.List.of(7L));
            assignments.create(100,new CoachAssignments.Edit("Quiz",java.util.List.of("alice"),java.util.List.of(7L),
                    now.minusSeconds(1),now.plusSeconds(60)));
            return new CoachRemote.Reply("restricted",null);
        });
        deliver();
        assertThat(sessions.eligibility(alice,10).available()).isFalse();
        assertThatThrownBy(() -> sessions.read(alice,id)).isInstanceOf(BusinessException.class);
        assignments.delete(100,assignments.list(100).getFirst().id());
        assertThat(sessions.read(alice,id).status()).isEqualTo("FAILED");
        assertThat(sessions.read(alice,id).message()).doesNotContain("restricted");
    }

    @Test
    void dailyQuotaSurvivesDeletionAndLegacySubmissionsAllowSelfTest() {
        settings.setDailyUserLimit(1);
        when(remote.submission(10,1)).thenReturn(new CoachRemote.Submission(1,7,null,"legacy","CPP"));
        String id = ready();
        sessions.delete(alice,id);
        assertThatThrownBy(() -> sessions.create(alice,10,true,"new")).isInstanceOf(BusinessException.class)
                .hasMessageContaining("上限");
    }

    @Test
    void sevenDayExpiryIsEnforcedBeforeTheCleanupJobRuns() {
        var now = java.time.Instant.now();
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        var first = new CoachSessions(jdbc,transaction,assignments,remote,users,settings,Clock.fixed(now,java.time.ZoneOffset.UTC));
        var expired = new CoachSessions(jdbc,transaction,assignments,remote,users,settings,
                Clock.fixed(now.plus(java.time.Duration.ofDays(7)),java.time.ZoneOffset.UTC));
        var id = first.create(alice,10,true,"one").id();
        assertThatThrownBy(() -> expired.read(alice,id)).isInstanceOf(BusinessException.class);
        expired.maintain();
        assertThat(first.eligibility(alice,10).sessionId()).isNull();
    }

    @Test
    void relayConfirmationAndRepeatedBrokerDeliveryCannotReplayModelCalls() {
        var id = sessions.create(alice,10,true,"one").id();
        var relay = new CoachDispatch(jdbc);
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
        assertThatThrownBy(() -> sessions.create(alice, 10, false, "first")).isInstanceOf(BusinessException.class);
        var first = sessions.create(alice, 10, true, "first");
        assertThat(sessions.create(alice, 10, true, "again")).isEqualTo(first);
        assertThat(sessions.read(alice, first.id()).status()).isEqualTo("QUEUED");
        when(remote.step(any(),any())).thenReturn(new CoachRemote.Reply("检查输出边界", null));
        var relay = new CoachDispatch(jdbc);
        relay.received(relay.pending().getFirst());
        sessions.processOne();
        sessions.processOne();
        assertThat(sessions.read(alice, first.id()).message()).isEqualTo("检查输出边界");
        verify(remote, times(1)).step(any(),any());
    }
}
