package com.example.contest.service.impl;

import com.example.submission.service.impl.JudgeServiceImpl;

import com.example.contest.domain.LocalContestFactsDirectory;
import com.example.contest.mapper.ContestRegistrationMapper;
import java.time.Clock;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.CaseStatus;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.SandboxSlots;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.problem.service.ProblemService;
import com.example.submission.dispatch.JudgeAttempt;
import com.example.submission.dispatch.JudgeExecutionTestFixture;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JudgeServiceImplMetricsTests {
    @Test
    void persistsReportedAndRawMetricsForEveryCase() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SubmissionEntity.class
        );
        SubmissionMapper submissionMapper = mock(SubmissionMapper.class);
        SubmissionCaseMapper caseMapper = mock(SubmissionCaseMapper.class);
        ProblemService problemService = mock(ProblemService.class);
        SandboxExecutionService sandbox = mock(SandboxExecutionService.class);
        SandboxSlots slots = mock(SandboxSlots.class);
        ContestMapper contestMapper = mock(ContestMapper.class);
        ContestProblemMapper contestProblemMapper = mock(ContestProblemMapper.class);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(slots).run(any(Runnable.class));

        SubmissionEntity submission = new SubmissionEntity();
        submission.setId(1L);
        submission.setProblemId(7L);
        submission.setEvaluationVersion("f".repeat(64));
        submission.setEvaluationScoringPolicy("LIBRARY_FAIL_FAST_V1");
        submission.setProblemKey("hello");
        submission.setLanguage(Language.JAVA21.name());
        submission.setSourceCode("public class Main { public static void main(String[] args) {} }");
        submission.setStatus(SubmissionStatus.QUEUED.name());
        when(submissionMapper.selectById(1L)).thenReturn(submission);
        // Judge writes are rejudge-round fenced; report a hit for the round under test.
        when(submissionMapper.update(any())).thenReturn(1);

        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("hello");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        when(problemService.getProblemEntityIncludingArchived("hello")).thenReturn(problem);

        TestCaseEntity testCase = new TestCaseEntity();
        testCase.setCaseIndex(1);
        testCase.setInputData("");
        testCase.setExpectedOutput("Hello\n");
        testCase.setSample(true);
        when(problemService.listTestCases(7L)).thenReturn(List.of(testCase));

        SandboxExecutionService.CompiledProgram program =
                new SandboxExecutionService.CompiledProgram(Language.JAVA21, new byte[]{1}, "/");
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(
                new SandboxExecutionService.Compilation(true, program, "", "")
        );
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenReturn(
                new SandboxExecutionService.RunResult(
                        false, false, false, 0, 0,
                        2, 512, "Hello\n", "", true,
                        1_250, 31_250, 80_000, 50_000, 49_488,
                        "runtime-baseline-v1-java21"
                )
        );

        var evaluations = mock(ProblemEvaluationDirectory.class);
        when(evaluations.getEvaluation("f".repeat(64))).thenReturn(new ProblemEvaluationVO(
                "f".repeat(64), LocalDateTime.of(2026, 10, 21, 12, 0),
                new ProblemEvaluationDataVO(1,
                        new ProblemFactsVO(7L, "hello", false, "PUBLISHED", List.of(Language.JAVA21), true),
                        1000, 256, ProblemEvaluationDataVO.COMPARISON_POLICY, List.of(),
                        List.of(new ProblemEvaluationDataVO.Case(1, "", "Hello\n", true)))));
        JudgeServiceImpl service = new JudgeServiceImpl(submissionMapper, caseMapper, sandbox, slots, new LocalContestFactsDirectory(contestMapper, contestProblemMapper,
                        mock(ContestRegistrationMapper.class), Clock.systemDefaultZone()), evaluations, JudgeExecutionTestFixture.allow(caseMapper));
        service.judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        ArgumentCaptor<SubmissionCaseEntity> captor = ArgumentCaptor.forClass(SubmissionCaseEntity.class);
        verify(caseMapper).insert(captor.capture());
        SubmissionCaseEntity saved = captor.getValue();
        assertThat(saved.getStatus()).isEqualTo(CaseStatus.ACCEPTED.name());
        assertThat(saved.getTimeMs()).isEqualTo(2L);
        assertThat(saved.getTimeUs()).isEqualTo(1_250L);
        assertThat(saved.getCpuTimeUs()).isEqualTo(31_250L);
        assertThat(saved.getWallTimeUs()).isEqualTo(80_000L);
        assertThat(saved.getMemoryKb()).isEqualTo(512L);
        assertThat(saved.getRawMemoryKb()).isEqualTo(50_000L);
        assertThat(saved.getMemoryBaselineKb()).isEqualTo(49_488L);
        assertThat(saved.getMetricsVersion()).isEqualTo("runtime-baseline-v1-java21");
    }
}
