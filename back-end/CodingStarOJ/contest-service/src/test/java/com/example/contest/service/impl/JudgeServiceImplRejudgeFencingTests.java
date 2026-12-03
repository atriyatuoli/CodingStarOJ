package com.example.contest.service.impl;

import com.example.submission.service.impl.JudgeServiceImpl;

import com.example.contest.domain.LocalContestFactsDirectory;
import com.example.contest.mapper.ContestRegistrationMapper;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import java.time.Clock;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.Language;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Ticket 10 fencing: every judge write carries the rejudge round the task started with.
 * A write that no longer matches the round (0 rows) means a newer rejudge took the row over,
 * so the task must stop without publishing any stale progress or verdict.
 */
class JudgeServiceImplRejudgeFencingTests {
    private SubmissionMapper submissionMapper;
    private SubmissionCaseMapper caseMapper;
    private ProblemService problemService;
    private SandboxExecutionService sandbox;
    private ContestMapper contestMapper;
    private ContestProblemMapper contestProblemMapper;
    private SandboxSlots slots;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SubmissionEntity.class
        );
        submissionMapper = mock(SubmissionMapper.class);
        caseMapper = mock(SubmissionCaseMapper.class);
        problemService = mock(ProblemService.class);
        sandbox = mock(SandboxExecutionService.class);
        contestMapper = mock(ContestMapper.class);
        contestProblemMapper = mock(ContestProblemMapper.class);
        var contest = new ContestEntity();
        contest.setId(3L);
        contest.setScoringMode("ICPC");
        when(contestMapper.selectById(3L)).thenReturn(contest);
        var link = new ContestProblemEntity();
        link.setContestId(3L);
        link.setProblemId(7L);
        link.setScore(100);
        when(contestProblemMapper.selectOne(any())).thenReturn(link);
        slots = mock(SandboxSlots.class);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(slots).run(any(Runnable.class));
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(
                new SandboxExecutionService.Compilation(true,
                        new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/"), "", ""));
    }

    @Test
    void sameRoundRunWritesEveryUpdateWithTheRoundGuard() {
        SubmissionEntity submission = queuedSubmission(4L);
        when(submissionMapper.selectById(1L)).thenReturn(submission);
        when(submissionMapper.update(any())).thenReturn(1);
        ProblemEntity problem = problem();
        when(problemService.getProblemEntityIncludingArchived("hello")).thenReturn(problem);
        when(problemService.listTestCases(7L)).thenReturn(List.of(testCase(1, "1\n")));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong())).thenReturn(accepted("1\n"));

        service().judge(new JudgeAttempt("test-task", 1L, 4L, "test", 1L));

        verify(caseMapper).insert(any(SubmissionCaseEntity.class));
        List<LambdaUpdateWrapper<SubmissionEntity>> updates = capturedUpdates();
        assertThat(updates).hasSize(3);
        assertThat(updates).allSatisfy(update ->
                assertThat(update.getSqlSegment()).contains("rejudge_round ="));
        assertThat(updates.get(updates.size() - 1).getSqlSet())
                .contains("status=")
                .contains("verdict=")
                .contains("score=")
                .contains("finished_at=")
                .contains("score_computed_at=");
    }

    @Test
    void losingTheRoundStopsTheRunBeforeAnyFurtherWrite() {
        SubmissionEntity submission = queuedSubmission(4L);
        when(submissionMapper.selectById(1L)).thenReturn(submission);
        // A newer rejudge bumped the round in the meantime: the CAS misses.
        when(submissionMapper.update(any())).thenReturn(0);
        when(problemService.getProblemEntityIncludingArchived("hello")).thenReturn(problem());
        when(problemService.listTestCases(7L)).thenReturn(List.of(testCase(1, "1\n")));

        service().judge(new JudgeAttempt("test-task", 1L, 4L, "test", 1L));

        // Only the COMPILING transition was attempted; nothing else may be written.
        verify(submissionMapper, times(1)).update(any());
        verify(caseMapper, never()).insert(any(SubmissionCaseEntity.class));
        verify(sandbox, never()).compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString());
        verify(sandbox, never()).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
    }

    @SuppressWarnings("unchecked")
    private List<LambdaUpdateWrapper<SubmissionEntity>> capturedUpdates() {
        ArgumentCaptor<Wrapper<SubmissionEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(submissionMapper, times(3)).update(captor.capture());
        return captor.getAllValues().stream()
                .map(wrapper -> (LambdaUpdateWrapper<SubmissionEntity>) wrapper)
                .toList();
    }

    private JudgeServiceImpl service() {
        return new JudgeServiceImpl(submissionMapper, caseMapper, sandbox, slots, new LocalContestFactsDirectory(contestMapper, contestProblemMapper,
                        mock(ContestRegistrationMapper.class), Clock.systemDefaultZone()), new com.example.contest.service.impl.LegacyProblemEvaluationFixture(problemService), JudgeExecutionTestFixture.allow(caseMapper));
    }

    private SubmissionEntity queuedSubmission(long round) {
        SubmissionEntity submission = new SubmissionEntity();
        submission.setId(1L);
        submission.setUserId(9L);
        submission.setProblemId(7L);
        submission.setProblemKey("hello");
        submission.setContestId(3L);
        submission.setLanguage(Language.CPP17.name());
        submission.setSourceCode("int main() {}");
        submission.setStatus(SubmissionStatus.QUEUED.name());
        submission.setVerdict(Verdict.PENDING.name());
        submission.setRejudgeRound(round);
        return submission;
    }

    private ProblemEntity problem() {
        ProblemEntity problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("hello");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        return problem;
    }

    private TestCaseEntity testCase(int index, String expected) {
        TestCaseEntity testCase = new TestCaseEntity();
        testCase.setCaseIndex(index);
        testCase.setInputData("");
        testCase.setExpectedOutput(expected);
        testCase.setSample(false);
        return testCase;
    }

    private SandboxExecutionService.RunResult accepted(String stdout) {
        return new SandboxExecutionService.RunResult(
                false, false, false, 0, 0,
                2, 512, stdout, "", true,
                1_250, 31_250, 80_000, 50_000, 49_488, "runtime-baseline-v1-cpp17"
        );
    }
}
