package com.example.server.contest;

import com.example.pojo.entity.ContestRegistrationEntity;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.exception.GlobalExceptionHandler;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.server.controller.SubmissionController;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.mapper.ContestRegistrationMapper;
import com.example.server.service.ContestVisibilityService;
import com.example.server.service.JudgeService;
import com.example.server.dispatch.DispatchTestStore;
import com.example.server.service.ProblemService;
import com.example.server.service.UserService;
import com.example.server.service.impl.SubmissionServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Public submission JSON boundary with real admission rules; stores/execution are fixtures. */
class ContestSubmissionHttpTests {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 22, 12, 0);
    private MockMvc client;
    private ContestEntity contest;
    private ContestRegistrationMapper registrations;
    private ProblemEvaluationDirectory evaluations;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SubmissionEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestProblemEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContestRegistrationEntity.class);
        SubmissionMapper submissions = mock(SubmissionMapper.class);
        SubmissionCaseMapper cases = mock(SubmissionCaseMapper.class);
        ProblemService problems = mock(ProblemService.class);
        UserService users = mock(UserService.class);
        when(users.requireCurrentUser()).thenReturn(new CurrentUser(10L, "student", "Student", UserRole.STUDENT));
        Map<Long, SubmissionEntity> stored = new HashMap<>();
        when(submissions.insert(any(SubmissionEntity.class))).thenAnswer(invocation -> {
            SubmissionEntity row = invocation.getArgument(0);
            row.setId((long) stored.size() + 1);
            stored.put(row.getId(), row);
            return 1;
        });
        when(submissions.selectById(any())).thenAnswer(invocation -> stored.get(invocation.getArgument(0)));
        ContestMapper contests = mock(ContestMapper.class);
        contest = new ContestEntity();
        contest.setId(3L);
        contest.setStatus("PUBLISHED");
        contest.setScoringMode("IOI");
        contest.setStartAt(NOW);
        contest.setEndAt(NOW.plusHours(1));
        when(contests.selectById(3L)).thenReturn(contest);
        ContestProblemMapper links = mock(ContestProblemMapper.class);
        ContestProblemEntity link = new ContestProblemEntity();
        link.setContestId(3L);
        link.setProblemId(7L);
        link.setScore(250);
        when(links.selectOne(any())).thenReturn(link);
        registrations = mock(ContestRegistrationMapper.class);
        when(registrations.selectCount(any())).thenReturn(1L);
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        when(problems.getProblemEntity("a-plus-b")).thenReturn(problem);
        when(problems.supports(problem, Language.CPP17)).thenReturn(true);
        evaluations = mock(ProblemEvaluationDirectory.class);
        var facts = new ProblemFactsVO(7L, "a-plus-b", false, "PUBLISHED", List.of(Language.CPP17), true);
        when(evaluations.getFacts("a-plus-b")).thenReturn(facts);
        when(evaluations.capture("a-plus-b")).thenReturn(new ProblemEvaluationVO("f".repeat(64), NOW,
                new ProblemEvaluationDataVO(1, facts, 1000, 256, ProblemEvaluationDataVO.COMPARISON_POLICY,
                        List.of(), List.of())));
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        SubmissionServiceImpl service = new SubmissionServiceImpl(submissions, cases, users,
                new JudgeProperties(), new LocalContestFactsDirectory(contests, links, registrations, Clock.fixed(NOW.atZone(zone).toInstant(), zone)), mock(ContestVisibilityService.class), Clock.fixed(NOW.atZone(zone).toInstant(), zone), evaluations, DispatchTestStore.fixture(submissions));
        client = MockMvcBuilders.standaloneSetup(new SubmissionController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void publicSubmissionBindsTheContestVersionAndIgnoresForgedTimeAndTeacherFields() throws Exception {
        client.perform(post("/api/submissions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"problemId":"a-plus-b","contestId":3,"language":"CPP17","sourceCode":"int main() {}",
                         "receivedAt":"2020-01-01T00:00:00","createdAt":"2020-01-01T00:00:00","teacher":true}
                        """))
                .andExpect(status().isAccepted());
        client.perform(get("/api/submissions/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("WAITING_DISPATCH"))
                .andExpect(jsonPath("$.data.evaluationBasis").value("FIXED"))
                .andExpect(jsonPath("$.data.scoringPolicy").value("CONTEST_IOI_HIDDEN_V1"))
                .andExpect(jsonPath("$.data.createdAt").value("2026-10-22T12:00:00"));
    }

    @Test
    void aPastClientTimeAndTeacherFlagCannotReopenTheEndedContest() throws Exception {
        contest.setStartAt(NOW.minusHours(1));
        contest.setEndAt(NOW);
        client.perform(post("/api/submissions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"problemId":"a-plus-b","contestId":3,"language":"CPP17","sourceCode":"int main() {}",
                         "receivedAt":"2026-10-22T11:59:59","createdAt":"2026-10-22T11:59:59","teacher":true}
                        """))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("CONTEST_ENDED"));
        client.perform(get("/api/submissions/1")).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void archivedProblemIsRejectedBeforeContestWindowOrRegistration(boolean ended) throws Exception {
        when(evaluations.getFacts("a-plus-b")).thenReturn(new ProblemFactsVO(
                7L, "a-plus-b", true, "PUBLISHED", List.of(Language.CPP17), true));
        if (ended) {
            contest.setStartAt(NOW.minusHours(1));
            contest.setEndAt(NOW);
        } else {
            when(registrations.selectCount(any())).thenReturn(0L);
        }
        client.perform(post("/api/submissions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"problemId":"a-plus-b","contestId":3,"language":"CPP17","sourceCode":"int main() {}"}
                        """))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("PROBLEM_NOT_FOUND"));
        client.perform(get("/api/submissions/1")).andExpect(status().isNotFound());
    }
}
