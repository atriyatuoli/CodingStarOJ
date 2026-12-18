package com.example.submission.service.impl;

import com.example.submission.service.impl.JudgeServiceImpl;

import com.example.contest.domain.LocalContestFactsDirectory;
import com.example.contest.mapper.ContestRegistrationMapper;
import java.time.Clock;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.Language;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.pojo.vo.ExecutionLimits;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.SandboxSlots;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import com.example.submission.dispatch.JudgeAttempt;
import com.example.submission.dispatch.JudgeExecutionTestFixture;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JudgeServiceImplScoringTests {
    private SubmissionMapper submissionMapper;
    private SubmissionCaseMapper caseMapper;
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
        sandbox = mock(SandboxExecutionService.class);
        contestMapper = mock(ContestMapper.class);
        contestProblemMapper = mock(ContestProblemMapper.class);
        slots = mock(SandboxSlots.class);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(slots).run(any(Runnable.class));
        // Every judge write is round-fenced; a successful round must report a row hit.
        when(submissionMapper.update(any())).thenReturn(1);
        when(sandbox.compile(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString())).thenReturn(
                new SandboxExecutionService.Compilation(true,
                        new SandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/"), "", ""));
    }

    @Test
    void legacyContestSubmissionUsesCurrentBaseLimitsForRemovedLanguage() {
        SubmissionEntity submission = contestSubmission();
        submission.setLanguage(Language.JAVA21.name());
        stubContest(ContestScoringMode.ICPC, 40);
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), eq(""), eq(1000L), eq(256L)))
                .thenReturn(accepted("1\n"));

        judge(submission, problem(), List.of(testCase(1, "1\n")))
                .judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        verify(sandbox).compile(any(SandboxExecutionService.ExecutionAttempt.class), eq(Language.JAVA21), anyString());
        assertThat(persistedVerdict()).isEqualTo(Verdict.ACCEPTED.name());
    }

    @Test
    void savesAllCasesInOrderedBatchesIncludingTheRemainder() {
        stubContest(ContestScoringMode.IOI, 40);
        var cases = java.util.stream.IntStream.rangeClosed(1, 41).mapToObj(i -> testCase(i, "1")).toList();
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(accepted("1"));

        judge(contestSubmission(), problem(), cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        ArgumentCaptor<List<SubmissionCaseEntity>> batches = ArgumentCaptor.captor();
        verify(caseMapper, times(3)).insertCases(batches.capture());
        assertThat(batches.getAllValues()).extracting(List::size).containsExactly(20, 20, 1);
        assertThat(batches.getAllValues().stream().flatMap(List::stream).map(SubmissionCaseEntity::getCaseIndex))
                .containsExactlyElementsOf(cases.stream().map(TestCaseEntity::getCaseIndex).toList());
    }

    @Test
    void ioiSubmissionRunsEveryCaseAndStoresPartialScore() {
        SubmissionEntity submission = contestSubmission();
        ProblemEntity problem = problem();
        stubContest(ContestScoringMode.IOI, 40);
        List<TestCaseEntity> cases = List.of(testCase(1, "1\n"), testCase(2, "2\n"), testCase(3, "3\n"));
        // Two cases pass, the last one exceeds the time limit: 40 * 2 / 3 floors to 26.
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(accepted("1\n"), accepted("2\n"), timedOut());

        judge(submission, problem, cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        verify(sandbox, times(3)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        assertThat(persistedScore()).isEqualTo(26);
        assertThat(persistedVerdict()).isEqualTo(Verdict.TIME_LIMIT_EXCEEDED.name());
        verify(caseMapper).insertCases(argThat(rows -> rows.size() == 3));
    }

    @Test
    void ioiSubmissionWithEveryCaseAcceptedScoresFullProblemScore() {
        SubmissionEntity submission = contestSubmission();
        ProblemEntity problem = problem();
        stubContest(ContestScoringMode.IOI, 40);
        List<TestCaseEntity> cases = List.of(testCase(1, "1\n"), testCase(2, "2\n"));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(accepted("1\n"), accepted("2\n"));

        judge(submission, problem, cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        assertThat(persistedScore()).isEqualTo(40);
        assertThat(persistedVerdict()).isEqualTo(Verdict.ACCEPTED.name());
    }

    @Test
    void aBoundContestKeepsItsIoiPolicyAndPointsWhenCurrentContestFactsChange() {
        SubmissionEntity submission = contestSubmission();
        submission.setEvaluationVersion("f".repeat(64));
        submission.setEvaluationScoringPolicy("CONTEST_IOI_HIDDEN_V1");
        submission.setEvaluationProblemScore(250);
        stubContest(ContestScoringMode.ICPC, 1000);
        List<TestCaseEntity> cases = List.of(sampleCase(1, "1\n"), testCase(2, "2\n"), testCase(3, "3\n"));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(wrongAnswer(), accepted("3\n"));

        judge(submission, problem(), cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        assertThat(persistedScore()).isEqualTo(125);
        assertThat(persistedVerdict()).isEqualTo(Verdict.WRONG_ANSWER.name());
    }

    @Test
    void icpcSubmissionStopsAtFirstFailureAndStoresZero() {
        SubmissionEntity submission = contestSubmission();
        ProblemEntity problem = problem();
        stubContest(ContestScoringMode.ICPC, 40);
        List<TestCaseEntity> cases = List.of(testCase(1, "1\n"), testCase(2, "2\n"), testCase(3, "3\n"));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(accepted("1\n"), wrongAnswer());

        judge(submission, problem, cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        verify(sandbox, times(2)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        assertThat(persistedScore()).isZero();
    }

    @Test
    void librarySubmissionKeepsFailFastAndNeverWritesAScore() {
        SubmissionEntity submission = contestSubmission();
        submission.setContestId(null);
        ProblemEntity problem = problem();
        stubContest(ContestScoringMode.IOI, 40);
        List<TestCaseEntity> cases = List.of(testCase(1, "1\n"), testCase(2, "2\n"));
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(accepted("1\n"));

        judge(submission, problem, cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        verify(sandbox, times(2)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        assertThat(persistedScore()).isNull();
    }

    @Test
    void ioiOnlyHiddenCasesCountTowardsScore() {
        SubmissionEntity submission = contestSubmission();
        ProblemEntity problem = problem();
        stubContest(ContestScoringMode.IOI, 40);
        List<TestCaseEntity> cases = List.of(
                sampleCase(1, "1\n"),
                testCase(2, "2\n"),
                testCase(3, "3\n")
        );
        // The sample fails but is ignored; one of two hidden cases passes => 40 * 1 / 2 = 20.
        when(sandbox.run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong()))
                .thenReturn(wrongAnswer(), accepted("3\n"));

        judge(submission, problem, cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        verify(sandbox, times(2)).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        assertThat(persistedScore()).isEqualTo(20);
        verify(caseMapper).insertCases(argThat(rows -> rows.size() == 2));
    }

    @Test
    void ioiWithoutHiddenCasesFailsClosed() {
        SubmissionEntity submission = contestSubmission();
        ProblemEntity problem = problem();
        stubContest(ContestScoringMode.IOI, 40);
        List<TestCaseEntity> cases = List.of(sampleCase(1, "1\n"));

        judge(submission, problem, cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        verify(sandbox, never()).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        assertThat(persistedScore()).isZero();
        assertThat(persistedStatus()).isEqualTo(SubmissionStatus.FAILED.name());
        assertThat(persistedVerdict()).isEqualTo(Verdict.SYSTEM_ERROR.name());
    }

    @Test
    void icpcWithoutHiddenCasesAlsoFailsClosed() {
        SubmissionEntity submission = contestSubmission();
        ProblemEntity problem = problem();
        stubContest(ContestScoringMode.ICPC, 40);
        List<TestCaseEntity> cases = List.of(sampleCase(1, "1\n"));

        judge(submission, problem, cases).judge(new JudgeAttempt("test-task", 1L, 0L, "test", 1L));

        verify(sandbox, never()).run(any(SandboxExecutionService.ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
        assertThat(persistedScore()).isZero();
        assertThat(persistedStatus()).isEqualTo(SubmissionStatus.FAILED.name());
        assertThat(persistedVerdict()).isEqualTo(Verdict.SYSTEM_ERROR.name());
    }
    @Test
    void ioiPartialScoreUsesLongMultiplication() {
        assertThat(JudgeServiceImpl.ioiPartialScore(100000, 3, 7)).isEqualTo(42857);
        assertThat(JudgeServiceImpl.ioiPartialScore(100000, 7, 7)).isEqualTo(100000);
        assertThat(JudgeServiceImpl.ioiPartialScore(100, 3, 7)).isEqualTo(42);
    }

    private String persistedStatus() {
        LambdaUpdateWrapper<SubmissionEntity> update = lastScoreUpdate();
        if (update == null) return null;
        return update.getParamNameValuePairs().values().stream()
                .filter(String.class::isInstance).map(String.class::cast)
                .filter(value -> {
                    for (SubmissionStatus status : SubmissionStatus.values()) {
                        if (status.name().equals(value)) return true;
                    }
                    return false;
                }).findFirst().orElse(null);
    }
    private Integer persistedScore() {
        LambdaUpdateWrapper<SubmissionEntity> update = lastScoreUpdate();
        if (update == null) return null;
        Object value = update.getParamNameValuePairs().values().stream()
                .filter(Integer.class::isInstance).findFirst().orElse(null);
        return (Integer) value;
    }

    private String persistedVerdict() {
        LambdaUpdateWrapper<SubmissionEntity> update = lastScoreUpdate();
        if (update == null) return null;
        return update.getParamNameValuePairs().values().stream()
                .filter(String.class::isInstance).map(String.class::cast)
                .filter(value -> {
                    for (Verdict verdict : Verdict.values()) {
                        if (verdict.name().equals(value)) return true;
                    }
                    return false;
                }).findFirst().orElse(null);
    }

    @SuppressWarnings("unchecked")
    private LambdaUpdateWrapper<SubmissionEntity> lastScoreUpdate() {
        ArgumentCaptor<Wrapper<SubmissionEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(submissionMapper, atLeastOnce()).update(captor.capture());
        return captor.getAllValues().stream()
                .map(wrapper -> (LambdaUpdateWrapper<SubmissionEntity>) wrapper)
                .filter(wrapper -> wrapper.getSqlSet().contains("score="))
                .reduce((first, second) -> second)
                .orElse(null);
    }

    private JudgeServiceImpl judge(
            SubmissionEntity submission,
            ProblemEntity problem,
            List<TestCaseEntity> cases
    ) {
        when(submissionMapper.selectById(submission.getId())).thenReturn(submission);
        var evaluations = mock(ProblemEvaluationDirectory.class);
        var evaluationCases = cases.stream().map(item -> new ProblemEvaluationDataVO.Case(
                item.getCaseIndex(), item.getInputData(), item.getExpectedOutput(),
                Boolean.TRUE.equals(item.getSample()))).toList();
        var currentLanguages = List.of(Language.PYTHON3, Language.CPP17);
        var current = new ProblemEvaluationDataVO(2, new ProblemFactsVO(problem.getId(), problem.getProblemKey(),
                false, "PUBLISHED", currentLanguages, true), problem.getTimeLimitMs(), problem.getMemoryLimitMb(),
                ProblemEvaluationDataVO.COMPARISON_POLICY, List.of(), evaluationCases,
                ExecutionLimits.forLanguages(currentLanguages, problem.getTimeLimitMs(), problem.getMemoryLimitMb()));
        when(evaluations.capture(problem.getProblemKey()))
                .thenReturn(new ProblemEvaluationVO("a".repeat(64), LocalDateTime.now(), current));
        if (submission.getContestId() == null || submission.getEvaluationVersion() != null) {
            if (submission.getContestId() == null) {
                submission.setEvaluationVersion("f".repeat(64));
                submission.setEvaluationScoringPolicy("LIBRARY_FAIL_FAST_V1");
            }
            var data = new ProblemEvaluationDataVO(1,
                    new ProblemFactsVO(problem.getId(), problem.getProblemKey(), false,
                            "PUBLISHED", List.of(Language.CPP17), true),
                    problem.getTimeLimitMs(), problem.getMemoryLimitMb(),
                    ProblemEvaluationDataVO.COMPARISON_POLICY, List.of(), evaluationCases);
            when(evaluations.getEvaluation("f".repeat(64))).thenReturn(new ProblemEvaluationVO(
                    "f".repeat(64), LocalDateTime.of(2026, 10, 21, 12, 0), data));
        }
        return new JudgeServiceImpl(submissionMapper, caseMapper, sandbox, slots, new LocalContestFactsDirectory(contestMapper, contestProblemMapper,
                        mock(ContestRegistrationMapper.class), Clock.systemDefaultZone()), evaluations, JudgeExecutionTestFixture.allow(caseMapper));
    }

    private SubmissionEntity contestSubmission() {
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
        return submission;
    }

    private ContestEntity contest(ContestScoringMode mode) {
        ContestEntity contest = new ContestEntity();
        contest.setId(3L);
        contest.setScoringMode(mode.name());
        return contest;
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
        TestCaseEntity testCase = testCase(index, expected, false);
        return testCase;
    }

    private TestCaseEntity sampleCase(int index, String expected) {
        return testCase(index, expected, true);
    }

    private TestCaseEntity testCase(int index, String expected, boolean sample) {
        TestCaseEntity testCase = new TestCaseEntity();
        testCase.setCaseIndex(index);
        testCase.setInputData("");
        testCase.setExpectedOutput(expected);
        testCase.setSample(sample);
        return testCase;
    }

    private SandboxExecutionService.RunResult accepted(String stdout) {
        return run(false, false, 0, stdout);
    }

    private SandboxExecutionService.RunResult wrongAnswer() {
        return run(false, false, 0, "totally wrong");
    }

    private SandboxExecutionService.RunResult timedOut() {
        return run(true, false, 0, "");
    }

    private SandboxExecutionService.RunResult run(boolean timedOut, boolean memoryExceeded,
                                                 int exitCode, String stdout) {
        return new SandboxExecutionService.RunResult(
                timedOut, memoryExceeded, false, exitCode, 0,
                2, 512, stdout, "", true,
                1_250, 31_250, 80_000, 50_000, 49_488, "runtime-baseline-v1-cpp17"
        );
    }

    private void stubContest(ContestScoringMode mode, int problemScore) {
        when(contestMapper.selectById(3L)).thenReturn(contest(mode));
        ContestProblemEntity link = new ContestProblemEntity();
        link.setContestId(3L);
        link.setProblemId(7L);
        link.setScore(problemScore);
        when(contestProblemMapper.selectOne(any())).thenReturn(link);
    }

}
