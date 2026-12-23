package com.example.problem;

import com.example.common.auth.SessionIdentity;
import com.example.common.web.auth.*;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.AiProblemStageVO;
import com.example.problem.ai.task.AiTaskStore;
import com.example.problem.controller.ProblemStageStreamController;
import com.example.problem.service.impl.ProblemStageStreamServiceImpl;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.session.MapSessionRepository;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class ProblemStageStreamTests {
    private final AiTaskStore tasks = mock(AiTaskStore.class);
    private final MapSessionRepository sessions = new MapSessionRepository(new ConcurrentHashMap<>());
    private final CurrentUser teacher = new CurrentUser(11L, "teacher", "Teacher", UserRole.TEACHER);
    private final UserIdentityDirectory identities = mock(UserIdentityDirectory.class);
    private MockHttpSession session;
    private MockMvc mvc;
    private final String url = "/api/admin/problem-generations/apg_test/events";

    @BeforeEach void setup() {
        var saved = sessions.createSession();
        saved.setAttribute(SessionIdentity.VERSION_ATTRIBUTE, "1");
        saved.setAttribute(SessionIdentity.USER_ID_ATTRIBUTE, "11");
        sessions.save(saved);
        session = new MockHttpSession(null, saved.getId());
        AuthContext.bind(teacher);
        var beans = new StaticListableBeanFactory();
        when(identities.findIdentity(11L)).thenReturn(teacher);
        beans.addBean("users", identities);
        beans.addBean("sessions", sessions);
        var controller = new ProblemStageStreamController(
                new ProblemStageStreamServiceImpl(tasks, beans.getBeanProvider(UserIdentityDirectory.class)),
                new org.springframework.beans.factory.ObjectProvider<SessionRepository<?>>() {
                    @Override public SessionRepository<?> getObject() { return sessions; }
                });
        mvc = MockMvcBuilders.standaloneSetup(controller).addInterceptors(new AuthInterceptor()).build();
        when(tasks.ownedProblemStatus("apg_test", 11L)).thenReturn(new AiTaskStore.ProblemState("FAILED","FAILED",9));
        when(tasks.problemStages("apg_test")).thenReturn(IntStream.rangeClosed(1, 9)
                .mapToObj(i -> new AiProblemStageVO(i, 1, "review", "COMPLETED", 1700000000000L,
                        10L, null, null, null, null, null)).toList());
    }

    @AfterEach void clear() { AuthContext.clear(); }

    @Test void eventSourceAcceptHeaderPreservesAuthorizationFailures() throws Exception {
        for (int code : new int[]{404, 403, 401}) {
            if (code == 404) AuthContext.bind(new CurrentUser(12L, "other", "Other", UserRole.TEACHER));
            if (code == 403) AuthContext.bind(new CurrentUser(11L, "student", "Student", UserRole.STUDENT));
            if (code == 401) AuthContext.clear();
            var response = mvc.perform(get(url).session(session).accept("text/event-stream")).andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(code);
            assertThat(response.getContentAsString()).doesNotContain("stages");
        }
    }

    @Test void resumeAndReset() throws Exception {
        var result = mvc.perform(get(url + "?after=1").session(session).header("Last-Event-ID", "5")).andReturn();
        result.getAsyncResult(5000);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("id:5\n")
                .containsSubsequence("id:6\n", "id:7\n", "id:8\n", "id:9\n", "event:terminal");
        var stale = mvc.perform(get(url).session(session).header("Last-Event-ID", "100")).andReturn();
        stale.getAsyncResult(5000);
        assertThat(stale.getResponse().getContentAsString()).contains("event:snapshot", "\"sequence\":1");
    }

    @Test void losingTeacherRoleBeforeDeliveryRevokesTheStream() throws Exception {
        when(identities.findIdentity(11L)).thenReturn(new CurrentUser(11L, "student", "Student", UserRole.STUDENT));
        var result = mvc.perform(get(url).session(session)).andReturn();
        result.getAsyncResult(5000);
        assertThat(result.getResponse().getContentAsString()).contains("event:revoked")
                .doesNotContain("event:state", "event:stage", "event:snapshot");
    }

    @Test void revokedSessionCannotReadAnotherEvent() throws Exception {
        when(tasks.ownedProblemStatus("apg_test", 11L)).thenReturn(new AiTaskStore.ProblemState("GENERATING","GENERATE",9));
        var result = mvc.perform(get(url + "?after=9").session(session)).andReturn();
        verify(tasks, timeout(3000)).problemStages("apg_test");
        sessions.deleteById(session.getId());
        result.getAsyncResult(5000);
        assertThat(result.getResponse().getContentAsString()).contains("event:revoked").doesNotContain("event:stage");
    }
}
