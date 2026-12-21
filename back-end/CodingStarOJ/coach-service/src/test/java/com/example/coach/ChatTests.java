package com.example.coach;

import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.enums.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatTests {
    final CurrentUser alice = new CurrentUser(1L, "alice", "", UserRole.STUDENT);
    final CurrentUserAccess access = mock(CurrentUserAccess.class);
    final CoachRemote remote = mock(CoachRemote.class);
    final UserIdentityDirectory users = mock(UserIdentityDirectory.class);
    final CoachSettings settings = new CoachSettings();
    final org.springframework.jdbc.core.JdbcTemplate jdbc = CoachAssignmentTests.database();
    final CoachAssignments assignments = new CoachAssignments(jdbc, remote);
    final CoachChat chat = new CoachChat(jdbc, new TransactionTemplate(
            new DataSourceTransactionManager(jdbc.getDataSource())),
            new PracticeAccess(remote, assignments, settings, Clock.systemUTC()), remote, users, settings, Clock.systemUTC());
    final ChatController api = new ChatController(chat, access);

    @Test
    void retriesCreateWithSameIntent() {
        var request = new CoachChat.Create("A", true, "local", "intent");
        assertThat(api.create(request).getData()).isEqualTo(api.create(request).getData());
        assertThat(api.list().getData()).hasSize(1);
    }

    @Test
    void expiredDuringAccessCheckNeverDispatches() {
        var id = api.create(new CoachChat.Create("A",true,"local")).getData().id();
        api.ask(id,new CoachChat.Ask("old","?",false,null,null));
        var later = Clock.offset(Clock.systemUTC(), java.time.Duration.ofMinutes(6));
        var restarted = new CoachChat(jdbc,new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())),
                new PracticeAccess(remote,assignments,settings,later),remote,users,settings,later);
        when(users.findIdentity(1L)).thenAnswer(call -> {
            restarted.maintain();
            api.ask(id,new CoachChat.Ask("new","why",false,null,null));
            return alice;
        });
        chat.process();
        verify(remote,never()).chat(any(),any());
        assertThat(api.read(id).getData()).extracting(CoachChat.Turn::status).containsExactly("FAILED","QUEUED");
    }

    ChatTests() {
        settings.setEnabled(true);
        settings.setProviderDisclosure("local");
        when(users.findIdentity(1L)).thenReturn(alice);
        when(access.requireCurrentUser()).thenReturn(alice);
        when(remote.topic("A")).thenReturn(new CoachRemote.Topic(7, "public"));
    }

    @Test
    void revocationDeletesLateReplyAndAnotherStudentCannotReadOrDelete() {
        var id = api.create(new CoachChat.Create("A", true, "local")).getData().id();
        var bob = new CurrentUser(2L,"bob","",UserRole.STUDENT);
        when(access.requireCurrentUser()).thenReturn(bob);
        assertThatThrownBy(() -> api.read(id)).hasMessageContaining("不可用");
        api.delete(id);
        when(access.requireCurrentUser()).thenReturn(alice);
        when(remote.reference(1,1)).thenReturn(new CoachRemote.Submission(2,7,null,"private","CPP"));
        assertThatThrownBy(() -> api.ask(id,new CoachChat.Ask("a","?",true,1L,null))).hasMessageContaining("不可用");
        when(remote.reference(1,1)).thenReturn(new CoachRemote.Submission(1,7,null,"mine","CPP"));
        api.ask(id,new CoachChat.Ask("a","?",true,1L,"snippet"));
        when(remote.chat(any(),any())).thenAnswer(call -> {
            api.delete(id);
            return new CoachRemote.Answer("late","枚举","推导","本地");
        });
        chat.process();
        verify(remote).chat(any(),argThat(r -> r.statement().equals("public") && r.sourceCode().equals("mine")));
        assertThat(api.list().getData()).isEmpty();
        assertThatThrownBy(() -> api.read(id)).hasMessageContaining("不可用");
    }

    @Test
    void expiringAndAssignmentRestrictedSessionsCannotDeliver() {
        var id = api.create(new CoachChat.Create("A", true, "local")).getData().id();
        api.ask(id,new CoachChat.Ask("x","?",false,null,null));
        when(remote.students(anyList())).thenReturn(java.util.List.of(new CoachRemote.Student(1,"alice")));
        when(remote.problems(anyList())).thenReturn(java.util.List.of(7L));
        var now = java.time.Instant.now();
        assignments.create(3,new CoachAssignments.Edit("Quiz",java.util.List.of("alice"),java.util.List.of(7L),
                now.minusSeconds(30),now.plusSeconds(300)));
        chat.process();
        verify(remote,never()).chat(any(),any());
        assertThatThrownBy(() -> api.read(id)).hasMessageContaining("不能辅导");
        var later = Clock.offset(Clock.systemUTC(), java.time.Duration.ofDays(8));
        var expired = new CoachChat(jdbc,new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())),
                new PracticeAccess(remote,assignments,settings,later),remote,users,settings,later);
        expired.maintain();
        assertThat(api.list().getData()).isEmpty();
    }

    @Test
    void asksWithoutSubmissionAndReconnectsWithoutRepeatingModelCall() {
        var id = api.create(new CoachChat.Create("A", true, "local")).getData().id();
        var ask = new CoachChat.Ask("one", "枚举", false, null, null);
        when(remote.chat(any(), any())).thenReturn(new CoachRemote.Answer("提示", "枚举", "推导", "本地"));
        api.ask(id, ask);
        chat.process();
        api.ask(id, ask);
        chat.process();
        assertThat(api.read(id).getData()).singleElement().satisfies(t -> assertThat(t.message()).isEqualTo("提示"));
        verify(remote).chat(any(), argThat(r -> r.statement() == null && r.sourceCode() == null));
    }
}
