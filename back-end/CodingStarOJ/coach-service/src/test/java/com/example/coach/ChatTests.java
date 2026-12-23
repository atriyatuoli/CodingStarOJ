package com.example.coach;

import com.example.coach.client.AssignmentAccess;
import com.example.coach.client.CoachRemote;
import com.example.coach.config.CoachSettings;
import com.example.coach.controller.ChatController;
import com.example.coach.mapper.CoachChatMapper;
import com.example.coach.service.CoachChatService;
import com.example.coach.service.PracticeAccess;
import com.example.coach.service.impl.CoachChatServiceImpl;
import com.example.pojo.dto.CoachChatAskDTO;
import com.example.pojo.dto.CoachChatCreateDTO;
import com.example.pojo.vo.CoachChatTurnVO;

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
    final org.springframework.jdbc.core.JdbcTemplate jdbc = CoachTestDatabase.jdbc();
    final AssignmentAccess assignments = mock(AssignmentAccess.class);
    final CoachChatService chat = createChat(Clock.systemUTC());
    final ChatController api = new ChatController(chat, access);

    private CoachChatService createChat(Clock clock) {
        return new CoachChatServiceImpl(CoachTestDatabase.mapper(jdbc, CoachChatMapper.class),
                new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())),
                new PracticeAccess(remote, assignments, settings), remote, users, settings, clock);
    }

    @Test
    void retriesCreateWithSameIntent() {
        var request = new CoachChatCreateDTO("A", true, "local", "intent");
        assertThat(api.create(request).getData()).isEqualTo(api.create(request).getData());
        assertThat(api.list().getData()).hasSize(1);
    }

    @Test
    void expiredDuringAccessCheckNeverDispatches() {
        var id = api.create(new CoachChatCreateDTO("A",true,"local")).getData().id();
        api.ask(id,new CoachChatAskDTO("old","?",false,null,null));
        var later = Clock.offset(Clock.systemUTC(), java.time.Duration.ofMinutes(6));
        var restarted = createChat(later);
        when(users.findIdentity(1L)).thenAnswer(call -> {
            restarted.maintain();
            api.ask(id,new CoachChatAskDTO("new","why",false,null,null));
            return alice;
        });
        chat.process();
        verify(remote,never()).chat(any(),any());
        assertThat(api.read(id).getData()).extracting(CoachChatTurnVO::status).containsExactly("FAILED","QUEUED");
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
        var id = api.create(new CoachChatCreateDTO("A", true, "local")).getData().id();
        var bob = new CurrentUser(2L,"bob","",UserRole.STUDENT);
        when(access.requireCurrentUser()).thenReturn(bob);
        assertThatThrownBy(() -> api.read(id)).hasMessageContaining("不可用");
        api.delete(id);
        when(access.requireCurrentUser()).thenReturn(alice);
        when(remote.reference(1,1)).thenReturn(new CoachRemote.Submission(2,7,null,"private","CPP"));
        assertThatThrownBy(() -> api.ask(id,new CoachChatAskDTO("a","?",true,1L,null))).hasMessageContaining("不可用");
        when(remote.reference(1,1)).thenReturn(new CoachRemote.Submission(1,7,null,"mine","CPP"));
        api.ask(id,new CoachChatAskDTO("a","?",true,1L,"snippet"));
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
        var id = api.create(new CoachChatCreateDTO("A", true, "local")).getData().id();
        api.ask(id,new CoachChatAskDTO("x","?",false,null,null));
        when(assignments.restricted(1L, 7L)).thenReturn(true);
        chat.process();
        verify(remote,never()).chat(any(),any());
        assertThatThrownBy(() -> api.read(id)).hasMessageContaining("请独立完成");
        var later = Clock.offset(Clock.systemUTC(), java.time.Duration.ofDays(8));
        var expired = createChat(later);
        expired.maintain();
        assertThat(api.list().getData()).isEmpty();
    }

    @Test
    void asksWithoutSubmissionAndReconnectsWithoutRepeatingModelCall() {
        var id = api.create(new CoachChatCreateDTO("A", true, "local")).getData().id();
        var ask = new CoachChatAskDTO("one", "枚举", false, null, null);
        when(remote.chat(any(), any())).thenReturn(new CoachRemote.Answer("提示", "枚举", "推导", "本地"));
        api.ask(id, ask);
        chat.process();
        api.ask(id, ask);
        chat.process();
        assertThat(api.read(id).getData()).singleElement().satisfies(t -> assertThat(t.message()).isEqualTo("提示"));
        verify(remote).chat(any(), argThat(r -> r.statement() == null && r.sourceCode() == null));
    }
    @Test
    void assignmentActivatedDuringModelRequestPreventsDelivery() {
        var id = api.create(new CoachChatCreateDTO("A", true, "local")).getData().id();
        api.ask(id, new CoachChatAskDTO("one", "?", false, null, null));
        when(remote.chat(any(), any())).thenAnswer(call -> {
            when(assignments.restricted(1L, 7L)).thenReturn(true);
            return new CoachRemote.Answer("late", "枚举", "推导", "模型辅助");
        });
        chat.process();
        when(assignments.restricted(1L, 7L)).thenReturn(false);
        var turn = api.read(id).getData().getFirst();
        assertThat(turn.status()).isEqualTo("FAILED");
        assertThat(turn.message()).isNull();
    }

    @Test
    void onlyEarlierCompletedTurnsEnterModelContextAndUsageSurvivesDeletion() {
        settings.setDailyUserLimit(2);
        var id = api.create(new CoachChatCreateDTO("A", true, "local")).getData().id();
        when(remote.chat(any(), any())).thenReturn(new CoachRemote.Answer("试一组", "枚举", "推导", "模型辅助"));
        api.ask(id, new CoachChatAskDTO("one", "怎么枚举", true, null, "private"));
        chat.process();
        api.ask(id, new CoachChatAskDTO("two", "继续", false, null, null));
        chat.process();
        verify(remote).chat(any(), argThat(request -> request.history().equals(java.util.List.of(
                new CoachRemote.History("怎么枚举", "试一组", "枚举", "推导", "提问、题面、片段")))
                && request.snippet() == null && request.statement() == null));
        api.delete(id);
        var next = api.create(new CoachChatCreateDTO("A", true, "local")).getData().id();
        assertThatThrownBy(() -> api.ask(next, new CoachChatAskDTO("three", "?", false, null, null)))
                .hasMessageContaining("次数已达上限");
    }
}
