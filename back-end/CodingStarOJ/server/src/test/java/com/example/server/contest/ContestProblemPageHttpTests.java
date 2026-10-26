package com.example.server.contest;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.contest.ContestFactsDirectory;
import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ContestRegistrationEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemFavoriteEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemMetadataVO;
import com.example.server.controller.ContestController;
import com.example.server.controller.ProblemController;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.ContestRegistrationMapper;
import com.example.server.mapper.ProblemFavoriteMapper;
import com.example.server.mapper.ProblemMapper;
import com.example.server.mapper.ProblemSolutionMapper;
import com.example.server.mapper.ProblemTagMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.server.service.ContestRegistrationService;
import com.example.submission.service.JudgeService;
import com.example.submission.dispatch.SubmissionDispatchStore;
import com.example.server.service.LeaderboardService;
import com.example.server.service.ProblemMetadataService;
import com.example.server.service.ProblemService;
import com.example.server.service.ProblemTagCatalogService;

import com.example.server.service.impl.ContestServiceImpl;
import com.example.server.service.impl.ContestVisibilityServiceImpl;
import com.example.server.service.impl.ProblemPersonalStateServiceImpl;
import com.example.server.service.impl.ProblemQueryServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Existing page endpoints with real contest visibility and personal-state enrichment. */
class ContestProblemPageHttpTests {
    private MockMvc client;
    private ContestRegistrationMapper registrations;
    private ContestEntity contest;
    private ProblemEntity problem;
    private CurrentUserAccess users;
    private ProblemService problems;

    @BeforeEach
    void setUp() {
        for (Class<?> type : List.of(ContestProblemEntity.class, ContestRegistrationEntity.class,
                ProblemFavoriteEntity.class, SubmissionEntity.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), type);
        }
        CurrentUser student = new CurrentUser(10L, "student", "Student", UserRole.STUDENT);
        AuthContext.bind(student);
        users = mock(CurrentUserAccess.class);
        when(users.requireCurrentUser()).thenReturn(student);
        LocalDateTime now = LocalDateTime.of(2026, 10, 22, 12, 0);
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        Clock clock = Clock.fixed(now.atZone(zone).toInstant(), zone);
        ContestMapper contests = mock(ContestMapper.class);
        contest = new ContestEntity();
        contest.setId(3L);
        contest.setStatus("PUBLISHED");
        contest.setScoringMode("IOI");
        contest.setStartAt(now);
        contest.setEndAt(now.plusHours(1));
        when(contests.selectById(3L)).thenReturn(contest);
        registrations = mock(ContestRegistrationMapper.class);
        when(registrations.selectCount(any())).thenReturn(1L);
        ContestProblemMapper links = mock(ContestProblemMapper.class);
        ContestProblemEntity link = new ContestProblemEntity();
        link.setContestId(3L);
        link.setProblemId(7L);
        link.setOrderIndex(1);
        link.setScore(250);
        when(links.selectList(any())).thenReturn(List.of(link));
        problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setPublicationStatus("PUBLISHED");
        ProblemMapper problemMapper = mock(ProblemMapper.class);
        when(problemMapper.selectById(7L)).thenReturn(problem);
        problems = mock(ProblemService.class);
        when(problems.getProblemEntity("a-plus-b")).thenAnswer(ignored -> {
            if (Boolean.TRUE.equals(problem.getArchived())) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
            return problem;
        });
        when(problems.getProblemEntityIncludingArchived("a-plus-b")).thenReturn(problem);
        when(problems.hasActiveReferenceSolution(7L)).thenReturn(true);
        when(problems.getProblemDetail("a-plus-b")).thenAnswer(ignored -> {
            ProblemDetailVO detail = new ProblemDetailVO();
            detail.setId("a-plus-b");
            detail.setPublicationStatus(problem.getPublicationStatus());
            detail.setArchived(problem.getArchived());
            detail.setReferenceReady(problems.hasActiveReferenceSolution(7L));
            return detail;
        });
        ContestFactsDirectory facts = mock(ContestFactsDirectory.class);
        when(facts.hiddenProblemIds(any())).thenReturn(Set.of(7L));
        SubmissionMapper submissions = mock(SubmissionMapper.class);
        when(submissions.selectObjs(any())).thenReturn(List.of());
        var visibility = new com.example.server.service.impl.ContestVisibilityServiceImpl(facts, mock(com.example.server.problem.LocalProblemEvaluationDirectory.class), mock(com.example.common.contest.ContestRejudgeDirectory.class), mock(com.example.server.problem.use.LocalProblemUseDirectory.class));

        ProblemFavoriteMapper favorites = mock(ProblemFavoriteMapper.class);
        when(favorites.selectObjs(any())).thenReturn(List.of(7L));
        var personal = new ProblemPersonalStateServiceImpl(favorites, mock(com.example.common.submission.SubmissionFactsDirectory.class), problems, users, visibility);
        ProblemMetadataService metadata = mock(ProblemMetadataService.class);
        when(metadata.getMetadata("a-plus-b")).thenReturn(new ProblemMetadataVO());
        var queries = new ProblemQueryServiceImpl(problems, problemMapper, mock(ProblemTagMapper.class),
                mock(ProblemTagCatalogService.class), personal, metadata);
        var catalog = new com.example.server.service.impl.LegacyProblemCatalogFixture(problemMapper,
                mock(ProblemSolutionMapper.class), problems, queries);
        var contestFacts = new com.example.server.contest.LocalContestFactsDirectory(contests, links, registrations, clock);
        var policy = new com.example.server.contest.ContestDetailPolicy(links, contestFacts, clock);
        var contestService = new ContestServiceImpl(contests, links, registrations, catalog, policy, users, clock,
                mock(com.example.server.coordination.contest.ContestChangeCoordinator.class));
        client = MockMvcBuilders.standaloneSetup(
                        new ContestController(contestService, mock(ContestRegistrationService.class), mock(LeaderboardService.class), catalog, users),
                        new ProblemController(problems, users, queries, personal, visibility))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void clearUser() {
        AuthContext.clear();
    }

    @Test
    void registeredStudentCanOpenHiddenContestProblemWithPersonalState() throws Exception {
        client.perform(get("/api/contests/3/problems/a-plus-b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("a-plus-b"))
                .andExpect(jsonPath("$.data.personalStateAvailable").value(true))
                .andExpect(jsonPath("$.data.favorite").value(true));
    }

    @Test
    void contestPageDoesNotOpenTheOrdinaryLibraryEntry() throws Exception {
        client.perform(get("/api/problems/a-plus-b")).andExpect(status().isNotFound());
        client.perform(get("/api/problems/a-plus-b/personal-status")).andExpect(status().isNotFound());
    }

    @Test
    void unregisteredStudentCannotOpenTheContestProblem() throws Exception {
        when(registrations.selectCount(any())).thenReturn(0L);
        client.perform(get("/api/contests/3/problems/a-plus-b"))
                .andExpect(status().isNotFound());
    }

    @Test
    void registeredStudentCannotOpenTheSetBeforeTheStartOrAnUnrelatedProblem() throws Exception {
        client.perform(get("/api/contests/3/problems/unrelated")).andExpect(status().isNotFound());
        contest.setStartAt(contest.getStartAt().plusMinutes(1));
        client.perform(get("/api/contests/3/problems/a-plus-b"))
                .andExpect(status().isNotFound());
    }

    @Test
    void teacherCanStillReviewAnArchivedProblemOfAnEndedContest() throws Exception {
        CurrentUser teacher = new CurrentUser(1L, "teacher", "Teacher", UserRole.TEACHER);
        AuthContext.bind(teacher);
        when(users.requireCurrentUser()).thenReturn(teacher);
        contest.setStartAt(contest.getStartAt().minusHours(2));
        contest.setEndAt(contest.getEndAt().minusHours(2));
        problem.setArchived(true);
        client.perform(get("/api/contests/3/problems/a-plus-b"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.archived").value(true));
    }

    @Test
    void registeredStudentCannotReadAContestProblemReturnedToDraft() throws Exception {
        problem.setPublicationStatus("DRAFT");
        client.perform(get("/api/contests/3/problems/a-plus-b"))
                .andExpect(status().isNotFound());
    }

    @Test
    void registeredStudentCannotReadAContestProblemWithoutAReferenceSolution() throws Exception {
        when(problems.hasActiveReferenceSolution(7L)).thenReturn(false);
        client.perform(get("/api/contests/3/problems/a-plus-b"))
                .andExpect(status().isNotFound());
    }
}
