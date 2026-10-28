package com.example.contest.domain;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.config.BrowserSecurityConfig;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ContestRegistrationEntity;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import com.example.contest.mapper.ContestRegistrationMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ContestFactsHttpTests.Application.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "management.endpoint.health.group.readiness.include=readinessState",
        "service.internal.caller-tokens.oj-core=fixture-core-token"})
@AutoConfigureMockMvc
class ContestFactsHttpTests {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 22, 12, 0);
    @Autowired private MockMvc client;
    @Autowired private ContestMapper contests;
    @Autowired private ContestProblemMapper links;
    @Autowired private ContestRegistrationMapper registrations;

    @BeforeEach
    void setUp() {
        reset(contests, links, registrations);
        for (Class<?> type : new Class<?>[]{ContestEntity.class, ContestProblemEntity.class, ContestRegistrationEntity.class}) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), type);
        }
        ContestEntity contest = new ContestEntity();
        contest.setId(3L);
        contest.setStatus("PUBLISHED");
        contest.setScoringMode("IOI");
        contest.setStartAt(NOW);
        contest.setEndAt(NOW.plusHours(1));
        when(contests.selectById(3L)).thenReturn(contest);
        ContestProblemEntity link = new ContestProblemEntity();
        link.setContestId(3L);
        link.setProblemId(7L);
        link.setScore(250);
        when(links.selectOne(any())).thenReturn(link);
        when(registrations.selectCount(any())).thenReturn(1L);
    }

    @Test
    void registeredSubmissionAtStartReceivesItsScoringAndTrialSnapshot() throws Exception {
        client.perform(post("/internal/v1/contests/3/admission")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"problemId":7,"userId":10,"teacher":false,"receivedAt":"2026-10-22T12:00:00"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.receivedAt").value("2026-10-22T12:00:00"))
                .andExpect(jsonPath("$.data.scoringMode").value("IOI"))
                .andExpect(jsonPath("$.data.problemScore").value(250))
                .andExpect(jsonPath("$.data.testSubmission").value(false));
    }

    @Test
    void hiddenFactsReturnOnlyTheRequestedHiddenIds() throws Exception {
        when(links.selectHiddenProblemIds(any(), any())).thenReturn(List.of(7L));
        client.perform(post("/internal/v1/contests/problems/visibility")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"problemIds\":[7,8]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.hiddenProblemIds[0]").value(7))
                .andExpect(jsonPath("$.data.hiddenProblemIds.length()").value(1));
    }

    @Test
    void theEndBoundaryWinsOverMissingMembershipAndRegistration() throws Exception {
        when(links.selectOne(any())).thenReturn(null);
        when(registrations.selectCount(any())).thenReturn(0L);
        admission(false, "2026-10-22T13:00:00", 409, "CONTEST_ENDED");
    }

    @Test
    void missingMembershipWinsOverMissingRegistration() throws Exception {
        when(links.selectOne(any())).thenReturn(null);
        when(registrations.selectCount(any())).thenReturn(0L);
        admission(false, "2026-10-22T12:00:00", 404, "PROBLEM_NOT_FOUND");
    }

    @Test
    void unregisteredStudentsCannotSubmitEvenWithAValidContestAndProblem() throws Exception {
        when(registrations.selectCount(any())).thenReturn(0L);
        admission(false, "2026-10-22T12:00:00", 403, "NOT_REGISTERED");
    }

    @Test
    void teacherTrialIsAllowedBeforeAndAfterTheWindowWithoutRegistration() throws Exception {
        when(registrations.selectCount(any())).thenReturn(0L);
        for (String receivedAt : List.of("2026-10-22T11:00:00", "2026-10-22T14:00:00")) {
            client.perform(post("/internal/v1/contests/3/admission")
                            .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"problemId\":7,\"userId\":10,\"teacher\":true,\"receivedAt\":\"" + receivedAt + "\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.testSubmission").value(true));
        }
    }

    @Test
    void cancelledAndDraftContestsStayNotFoundEvenForTeacherTrials() throws Exception {
        for (String state : List.of("DRAFT", "CANCELLED")) {
            ContestEntity contest = new ContestEntity();
            contest.setId(3L);
            contest.setStatus(state);
            when(contests.selectById(3L)).thenReturn(contest);
            admission(true, "2026-10-22T12:00:00", 404, "CONTEST_NOT_FOUND");
        }
    }

    @Test
    void protectionAndAffectedScopeAreExplicitContestOwnedFacts() throws Exception {
        when(links.selectProtectingContestIds(any(), any())).thenReturn(List.of(3L, 5L));
        when(links.selectLiveContestIdsByProblemAll(any(), any())).thenReturn(List.of(3L, 5L));
        for (String kind : List.of("protection", "affected")) {
            client.perform(get("/internal/v1/contests/problems/7/" + kind)
                            .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data[0]").value(3))
                    .andExpect(jsonPath("$.data[1]").value(5));
        }
    }

    @Test
    void browserIdentityHeadersCannotReadInternalFactsAndMalformedTimeIsRejected() throws Exception {
        client.perform(post("/internal/v1/contests/problems/visibility")
                        .header("X-User-Role", "TEACHER").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"problemIds\":[7]}"))
                .andExpect(status().isUnauthorized());
        client.perform(post("/internal/v1/contests/3/admission")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"problemId\":7,\"userId\":10,\"teacher\":false,\"receivedAt\":\"invalid\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unavailableVisibilityDoesNotBecomeAnEmptyPublicSet() throws Exception {
        when(links.selectHiddenProblemIds(any(), any())).thenReturn(null);
        client.perform(post("/internal/v1/contests/problems/visibility")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"problemIds\":[7]}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("CONTEST_FACTS_UNAVAILABLE"));
    }

    @Test
    void aFailedContestStoreIsReportedAsADependencyFailure() throws Exception {
        when(links.selectProtectingContestIds(any(), any())).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("private-database-address"));
        client.perform(get("/internal/v1/contests/problems/7/protection")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("CONTEST_FACTS_UNAVAILABLE"));
    }

    private void admission(boolean teacher, String receivedAt, int status, String message) throws Exception {
        client.perform(post("/internal/v1/contests/3/admission")
                        .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "fixture-core-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"problemId\":7,\"userId\":10,\"teacher\":"
                                + teacher + ",\"receivedAt\":\"" + receivedAt + "\"}"))
                .andExpect(status().is(status)).andExpect(jsonPath("$.message").value(message));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan("com.example.common.web.internal")
    @Import({JudgeProperties.class, BrowserSecurityConfig.class, GlobalExceptionHandler.class,
            LocalContestFactsDirectory.class, ContestFactsController.class})
    static class Application {
        @Bean ContestMapper contestMapper() { return mock(ContestMapper.class); }
        @Bean ContestProblemMapper contestProblemMapper() { return mock(ContestProblemMapper.class); }
        @Bean ContestRegistrationMapper registrationMapper() { return mock(ContestRegistrationMapper.class); }
        @Bean Clock clock() {
            ZoneId zone = ZoneId.of("Asia/Shanghai");
            return Clock.fixed(NOW.atZone(zone).toInstant(), zone);
        }
    }
}
