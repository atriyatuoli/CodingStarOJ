package com.example.contest.domain;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.problem.controller.ProblemAdminController;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import com.example.contest.mapper.ContestRegistrationMapper;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.submission.service.JudgeService;
import com.example.submission.dispatch.SubmissionDispatchStore;
import com.example.problem.service.ProblemMetadataService;
import com.example.problem.service.ProblemQueryService;
import com.example.problem.service.TestCaseIndexAllocator;
import com.example.problem.service.impl.ContestVisibilityServiceImpl;
import com.example.problem.service.impl.ProblemServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Public management entry points with real problem and contest protection rules. */
class ContestProblemProtectionHttpTests {
    private MockMvc client;
    private ProblemEntity problem;
    private List<Long> protections;
    private boolean storageUnavailable;

    @BeforeEach
    void setUp() {
        for (Class<?> type : List.of(ProblemEntity.class, ProblemSolutionEntity.class, TestCaseEntity.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), type);
        }
        problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setSupportedLanguages("CPP17");
        problem.setPublicationStatus("PUBLISHED");
        problem.setArchived(false);
        ProblemMapper problems = mock(ProblemMapper.class);
        when(problems.selectOne(any())).thenReturn(problem);
        when(problems.lockByKey("a-plus-b")).thenReturn(problem);
        when(problems.update(any(), any())).thenAnswer(ignored -> {
            problem.setArchived(true);
            return 1;
        });
        TestCaseMapper cases = mock(TestCaseMapper.class);
        when(cases.selectList(any())).thenReturn(List.of());
        var links = mock(ContestProblemMapper.class);
        protections = List.of(3L);
        storageUnavailable = false;
        var storage = mock(com.example.problem.mapper.ProblemUseMapper.class);
        when(storage.lockMetadataBlockers(eq(7L), any()))
                .thenAnswer(ignored -> {
                    if (storageUnavailable) throw new DataAccessResourceFailureException("Fixture database unavailable");
                    return protections;
                });
        Clock clock = Clock.systemUTC();
        var facts = new LocalContestFactsDirectory(mock(ContestMapper.class), links,
                mock(ContestRegistrationMapper.class), clock);
        var visibility = new com.example.problem.service.impl.ContestVisibilityServiceImpl(facts, new com.example.problem.domain.use.LocalProblemUseDirectory(storage, problems,
                        mock(org.springframework.transaction.PlatformTransactionManager.class),
                        mock(com.example.problem.domain.LocalProblemEvaluationDirectory.class),
                        tools.jackson.databind.json.JsonMapper.builder().build(), clock));
        var service = new ProblemServiceImpl(problems, cases, mock(TestCaseIndexAllocator.class),
                mock(ProblemSolutionMapper.class), visibility);
        client = MockMvcBuilders.standaloneSetup(new ProblemAdminController(service,
                        mock(ProblemMetadataService.class), mock(ProblemQueryService.class),
                        new com.example.problem.service.ProblemAdminCommands(service, mock(ProblemQueryService.class))))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unfinishedContestProtectsBothArchiveAndRestore(boolean archived) throws Exception {
        problem.setArchived(archived);
        client.perform(archived ? post("/api/admin/problems/a-plus-b/restore") : delete("/api/admin/problems/a-plus-b"))
                .andExpect(status().isConflict());
        client.perform(get("/api/admin/problems/a-plus-b"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.archived").value(archived));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void factsFailureCannotChangeTheArchiveState(boolean archived) throws Exception {
        problem.setArchived(archived);
        storageUnavailable = true;
        client.perform(archived ? post("/api/admin/problems/a-plus-b/restore") : delete("/api/admin/problems/a-plus-b"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("PROBLEM_USE_UNAVAILABLE"));
        client.perform(get("/api/admin/problems/a-plus-b"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.archived").value(archived));
    }

    @Test
    void removingTheLastProtectionAllowsArchiveAndRestoreAgain() throws Exception {
        protections = List.of();
        client.perform(delete("/api/admin/problems/a-plus-b")).andExpect(status().isOk());
        client.perform(get("/api/admin/problems/a-plus-b"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.archived").value(true));
        client.perform(post("/api/admin/problems/a-plus-b/restore"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.archived").value(false));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void repeatingAnUnchangedArchiveStateRemainsIdempotentDuringAFactsOutage(boolean archived) throws Exception {
        problem.setArchived(archived);
        storageUnavailable = true;
        client.perform(archived ? delete("/api/admin/problems/a-plus-b") : post("/api/admin/problems/a-plus-b/restore"))
                .andExpect(status().isOk());
        client.perform(get("/api/admin/problems/a-plus-b"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.archived").value(archived));
    }
}
