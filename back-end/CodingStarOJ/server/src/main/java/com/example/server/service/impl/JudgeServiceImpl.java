package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.contest.ContestFactsDirectory;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.CaseStatus;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.EvaluationScoringPolicy;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.judge.api.SandboxExecutionService;
import com.example.server.judge.ExecutionRequestException;
import com.example.server.judge.remote.SandboxSlots;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.JudgeService;
import com.example.server.dispatch.JudgeAttempt;
import com.example.server.dispatch.JudgeExecutionStore;
import com.example.pojo.enums.JudgeExecutionFailure;
import com.example.server.service.ProblemService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Service
public class JudgeServiceImpl implements JudgeService {
    private static final Logger log = LoggerFactory.getLogger(JudgeServiceImpl.class);

    private final SubmissionMapper submissionMapper;
    private final SubmissionCaseMapper submissionCaseMapper;
    private final ProblemService problemService;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots slots;
    private final ContestFactsDirectory contestFacts;
    private final ProblemEvaluationDirectory evaluations;
    private final JudgeExecutionStore executions;

    public JudgeServiceImpl(
            SubmissionMapper submissionMapper,
            SubmissionCaseMapper submissionCaseMapper,
            ProblemService problemService,
            SandboxExecutionService sandbox,
            SandboxSlots slots,
            ContestFactsDirectory contestFacts,
            ProblemEvaluationDirectory evaluations,
            JudgeExecutionStore executions
    ) {
        this.submissionMapper = submissionMapper;
        this.submissionCaseMapper = submissionCaseMapper;
        this.problemService = problemService;
        this.sandbox = sandbox;
        this.slots = slots;
        this.contestFacts = contestFacts;
        this.evaluations = evaluations;
        this.executions = executions;
    }

    @Override
    public void judge(JudgeAttempt attempt) {
        var run = new EvaluationRun(attempt, new java.util.ArrayList<>());
        try {
            slots.run(() -> judgeInSlot(run));
        } catch (StaleAttempt ex) {
            log.info("Discarded expired judge work: task={}, round={}, attempt={}", attempt.taskId(), attempt.round(), attempt.token());
        } catch (ExecutionRequestException ex) {
            log.warn("Judge transport failed: task={}, round={}, attempt={}, execution={}, reason={}, remoteState={}",
                    attempt.taskId(), attempt.round(), attempt.token(), ex.getCall().executionId(), ex.getReason(), ex.getRemoteState());
            executions.failed(attempt, ex.getRemoteState() == ExecutionRequestException.RemoteState.UNKNOWN
                    ? JudgeExecutionFailure.EXECUTION_STATE_UNKNOWN : JudgeExecutionFailure.EXECUTION_UNAVAILABLE);
        } catch (Exception ex) {
            log.warn("Judge infrastructure attempt failed: task={}, round={}, attempt={}", attempt.taskId(), attempt.round(), attempt.token());
            executions.failed(attempt, JudgeExecutionFailure.EXECUTION_UNAVAILABLE);
        }
    }

    /** Round owned by this judge task; a null column counts as the initial round 0. */
    private static long currentSubmissionRound(SubmissionEntity submission) {
        return submission.getRejudgeRound() == null ? 0L : submission.getRejudgeRound();
    }

    private void judgeInSlot(EvaluationRun run) {
        Long submissionId = run.attempt().submissionId();
        SubmissionEntity submission = submissionMapper.selectById(submissionId);
        if (submission == null || currentSubmissionRound(submission) != run.attempt().round()
                || !SubmissionStatus.QUEUED.name().equals(submission.getStatus()) || !executions.isOwned(run.attempt())) return;
        ProblemEntity problem;
        List<TestCaseEntity> cases;
        if (submission.getEvaluationVersion() != null || submission.getContestId() == null) {
            if (submission.getEvaluationVersion() == null) {
                finish(run, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR, null,
                        "Legacy submission has no fixed evaluation basis; submit again", null);
                return;
            }
            var bound = evaluations.getEvaluation(submission.getEvaluationVersion());
            var data = bound.data();
            if (!submission.getEvaluationVersion().equals(bound.evaluationVersion())
                    || !Objects.equals(submission.getProblemId(), data.problem().problemId())
                    || !submission.getProblemKey().equals(data.problem().problemKey())
                    || !data.problem().supportedLanguages().contains(Language.valueOf(submission.getLanguage()))
                    || !ProblemEvaluationDataVO.COMPARISON_POLICY.equals(data.comparisonPolicy())) {
                throw new IllegalStateException("Submission evaluation binding is invalid");
            }
            problem = new ProblemEntity();
            problem.setTimeLimitMs(data.timeLimitMs());
            problem.setMemoryLimitMb(data.memoryLimitMb());
            cases = data.cases().stream().map(item -> {
                TestCaseEntity testCase = new TestCaseEntity();
                testCase.setCaseIndex(item.caseIndex());
                testCase.setInputData(item.inputData());
                testCase.setExpectedOutput(item.expectedOutput());
                testCase.setSample(item.sample());
                return testCase;
            }).toList();
        } else {
            // Explicitly LEGACY contest tasks retain the previous path until versioned rejudge.
            // Newly accepted contest tasks always enter the immutable branch above.
            problem = problemService.getProblemEntityIncludingArchived(submission.getProblemKey());
            cases = problemService.listTestCases(problem.getId());
        }
        ContestScoring scoring = resolveScoring(submission);
        if (!updateSubmission(run, SubmissionStatus.COMPILING, Verdict.PENDING,
                null, null, LocalDateTime.now(), null, null)) {
            return;
        }

        SandboxExecutionService.Compilation compilation = sandbox.compile(
                run.executionAttempt(),
                Language.valueOf(submission.getLanguage()),
                submission.getSourceCode()
        );
        if (!compilation.success()) {
            finish(run, SubmissionStatus.FINISHED, Verdict.COMPILE_ERROR,
                    compilation.diagnostics(), compilation.message(), scoring.failureScore());
            return;
        }
        if (cases.isEmpty()) {
            finish(run, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR,
                    null, "No test cases are configured", scoring.failureScore());
            return;
        }
        List<TestCaseEntity> scoredHiddenCases = hiddenCases(cases);
        if (scoring.contest() && scoredHiddenCases.isEmpty()) {
            finish(run, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR,
                    null, "No hidden test cases are configured", scoring.failureScore());
            return;
        }
        List<TestCaseEntity> scoredCases = scoring.mode() == ContestScoringMode.IOI ? scoredHiddenCases : cases;

        if (!updateSubmission(run, SubmissionStatus.RUNNING, Verdict.PENDING,
                null, null, null, null, null)) {
            return;
        }
        if (scoring.mode() == ContestScoringMode.IOI) {
            judgeAllCases(run, problem, scoredCases, compilation.program(), scoring.problemScore());
        } else {
            judgeFailFast(run, problem, cases, compilation.program(), scoring);
        }
    }

    /**
     * Resolves how the submission is scored. A null mode means a plain library submission,
     * which keeps the historical fail-fast behaviour and stores no score at all.
     */
    private ContestScoring resolveScoring(SubmissionEntity submission) {
        if (submission.getContestId() == null) {
            if (!EvaluationScoringPolicy.LIBRARY_FAIL_FAST_V1.name().equals(submission.getEvaluationScoringPolicy())) {
                throw new IllegalStateException("Submission scoring binding is invalid");
            }
            return ContestScoring.library();
        }
        if (submission.getEvaluationVersion() == null) {
            var legacy = contestFacts.scoringContext(submission.getContestId(), submission.getProblemId());
            return new ContestScoring(legacy.scoringMode(), legacy.problemScore(), true);
        }
        ContestScoringMode mode = EvaluationScoringPolicy.valueOf(submission.getEvaluationScoringPolicy()).contestMode();
        Integer points = submission.getEvaluationProblemScore();
        if (points == null || points < 1 || points > 100000) {
            throw new IllegalStateException("Submission scoring binding is invalid");
        }
        return new ContestScoring(mode, points, true);
    }

    /** ICPC and library submissions: stop at the first case that is not accepted. */
    private void judgeFailFast(
            EvaluationRun run,
            ProblemEntity problem,
            List<TestCaseEntity> cases,
            SandboxExecutionService.CompiledProgram program,
            ContestScoring scoring
    ) {
        for (TestCaseEntity testCase : cases) {
            CaseDecision decision = runCase(run, problem, testCase, program);
            if (decision.status() != CaseStatus.ACCEPTED) {
                finish(run, SubmissionStatus.FINISHED, decision.verdict(), null,
                        decision.message(), scoring.failureScore());
                return;
            }
        }
        // ICPC does not rank by score, so a fully accepted submission stores the placeholder 1;
        // library submissions use the same marker so solved-count statistics stay uniform.
        finish(run, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, "Accepted", 1);
    }

    /** IOI hidden test cases: sample rows never contribute to numerator or denominator. */
    private List<TestCaseEntity> hiddenCases(List<TestCaseEntity> cases) {
        return cases.stream()
                .filter(testCase -> testCase != null && !Boolean.TRUE.equals(testCase.getSample()))
                .toList();
    }

    /**
     * IOI: every hidden test case runs, the best submission per problem is summed by the
     * scoreboard. The score stored here is this submission's own partial score:
     * problemScore * acceptedCases / hiddenCaseCount, floored as specified.
     */
    private void judgeAllCases(
            EvaluationRun run,
            ProblemEntity problem,
            List<TestCaseEntity> cases,
            SandboxExecutionService.CompiledProgram program,
            int problemScore
    ) {
        int accepted = 0;
        Verdict finalVerdict = Verdict.ACCEPTED;
        String finalMessage = "Accepted";
        for (TestCaseEntity testCase : cases) {
            CaseDecision decision = runCase(run, problem, testCase, program);
            if (decision.status() == CaseStatus.ACCEPTED) {
                accepted++;
                continue;
            }
            // The verdict shown to the user is the worst case seen, but judging keeps
            // going so the remaining cases still contribute to the partial score.
            if (finalVerdict == Verdict.ACCEPTED) {
                finalVerdict = decision.verdict();
                finalMessage = decision.message();
            }
        }
        int score = ioiPartialScore(problemScore, accepted, cases.size());
        finish(run, SubmissionStatus.FINISHED, finalVerdict, null, finalMessage, score);
    }

    /** IOI partial score: floor(problemScore * accepted / total) with long multiplication. */
    static int ioiPartialScore(int problemScore, int accepted, int totalCases) {
        if (totalCases <= 0) return 0;
        return (int) ((long) problemScore * accepted / totalCases);
    }

    private CaseDecision runCase(
            EvaluationRun evaluation,
            ProblemEntity problem,
            TestCaseEntity testCase,
            SandboxExecutionService.CompiledProgram program
    ) {
        if (!executions.isOwned(evaluation.attempt())) throw new StaleAttempt();
        SandboxExecutionService.RunResult run = sandbox.run(
                evaluation.executionAttempt(), program,
                testCase.getInputData(), problem.getTimeLimitMs(), problem.getMemoryLimitMb());
        if (!run.trustedMetrics()) throw new IllegalStateException("Untrusted execution metrics");
        CaseDecision decision = decide(testCase, run);
        collectCase(evaluation, testCase, decision, run);
        return decision;
    }

    private CaseDecision decide(TestCaseEntity testCase, SandboxExecutionService.RunResult run) {
        if (run.timedOut()) {
            return new CaseDecision(CaseStatus.TIME_LIMIT_EXCEEDED, Verdict.TIME_LIMIT_EXCEEDED,
                    "Time limit exceeded");
        }
        if (run.memoryExceeded()) {
            return new CaseDecision(CaseStatus.MEMORY_LIMIT_EXCEEDED, Verdict.MEMORY_LIMIT_EXCEEDED,
                    "Memory limit exceeded");
        }
        if (run.outputExceeded()) {
            return new CaseDecision(CaseStatus.WRONG_ANSWER, Verdict.WRONG_ANSWER,
                    "Output limit exceeded");
        }
        if (run.exitCode() != 0) {
            String message = run.stderr() == null || run.stderr().isBlank()
                    ? "Runtime error (exit code " + run.exitCode() + ")"
                    : run.stderr();
            return new CaseDecision(CaseStatus.RUNTIME_ERROR, Verdict.RUNTIME_ERROR, message);
        }
        if (!new com.example.common.judge.OutputComparator().matches(
                run.stdout(), testCase.getExpectedOutput())) {
            return new CaseDecision(CaseStatus.WRONG_ANSWER, Verdict.WRONG_ANSWER, "Wrong answer");
        }
        return new CaseDecision(CaseStatus.ACCEPTED, Verdict.ACCEPTED, "Accepted");
    }

    private void collectCase(
            EvaluationRun evaluation,
            TestCaseEntity testCase,
            CaseDecision decision,
            SandboxExecutionService.RunResult run
    ) {
        SubmissionCaseEntity entity = new SubmissionCaseEntity();
        entity.setSubmissionId(evaluation.attempt().submissionId());
        entity.setCaseIndex(testCase.getCaseIndex());
        entity.setStatus(decision.status().name());
        entity.setTimeMs(run.timeMs());
        entity.setTimeUs(run.timeUs());
        entity.setCpuTimeUs(run.cpuTimeUs());
        entity.setWallTimeUs(run.wallTimeUs());
        entity.setMemoryKb(run.memoryKb());
        entity.setRawMemoryKb(run.rawMemoryKb());
        entity.setMemoryBaselineKb(run.memoryBaselineKb());
        entity.setMetricsVersion(run.metricsVersion());
        entity.setMessage(decision.message());
        entity.setExpectedOutput(testCase.getExpectedOutput());
        entity.setActualOutput(run.stdout());
        entity.setSample(Boolean.TRUE.equals(testCase.getSample()));
        entity.setCreatedAt(LocalDateTime.now());
        evaluation.cases().add(entity);
    }

    private void finish(
            EvaluationRun run,
            SubmissionStatus status,
            Verdict verdict,
            String compileOutput,
            String runtimeMessage,
            Integer score
    ) {
        updateSubmission(run, status, verdict, compileOutput, runtimeMessage, null,
                LocalDateTime.now(), score);
    }

    /**
     * Fenced submission write. The rejudge round snapshot taken when this judge task started is
     * part of the WHERE clause, so a concurrent rejudge that bumped the round makes this update
     * miss; the task then stops instead of writing stale progress or a stale final verdict.
     *
     * @return {@code true} when the row still belonged to this round and was updated
     */
    private boolean updateSubmission(
            EvaluationRun run,
            SubmissionStatus status,
            Verdict verdict,
            String compileOutput,
            String runtimeMessage,
            LocalDateTime startedAt,
            LocalDateTime finishedAt,
            Integer score
    ) {
        var update = Wrappers.<SubmissionEntity>lambdaUpdate()
                .eq(SubmissionEntity::getId, run.attempt().submissionId())
                .eq(SubmissionEntity::getRejudgeRound, run.attempt().round())
                .set(SubmissionEntity::getStatus, status.name())
                .set(SubmissionEntity::getVerdict, verdict.name());
        if (compileOutput != null) update.set(SubmissionEntity::getCompileOutput, compileOutput);
        if (runtimeMessage != null) update.set(SubmissionEntity::getRuntimeMessage, runtimeMessage);
        if (startedAt != null) update.set(SubmissionEntity::getStartedAt, startedAt);
        if (finishedAt != null) update.set(SubmissionEntity::getFinishedAt, finishedAt);
        if (score != null) {
            update.set(SubmissionEntity::getScore, score)
                    .set(SubmissionEntity::getScoreComputedAt, LocalDateTime.now());
        }
        if (status == SubmissionStatus.FINISHED || status == SubmissionStatus.FAILED) {
            return executions.finish(run.attempt(), () -> {
                if (submissionMapper.update(update) != 1) return false;
                submissionCaseMapper.delete(Wrappers.<SubmissionCaseEntity>lambdaQuery()
                        .eq(SubmissionCaseEntity::getSubmissionId, run.attempt().submissionId()));
                for (var item : run.cases()) {
                    if (submissionCaseMapper.insert(item) != 1) throw new IllegalStateException("Case result was not saved");
                }
                return true;
            });
        }
        return executions.progress(run.attempt(), () -> submissionMapper.update(update) == 1);
    }

    private record EvaluationRun(JudgeAttempt attempt, List<SubmissionCaseEntity> cases) {
        private SandboxExecutionService.ExecutionAttempt executionAttempt() {
            return new SandboxExecutionService.ExecutionAttempt(attempt.taskId(), attempt.round(), Long.toString(attempt.token()));
        }
    }

    private static class StaleAttempt extends RuntimeException { }

    private record CaseDecision(CaseStatus status, Verdict verdict, String message) {
    }

    /**
     * Scoring context of one judge run. A null {@code mode} marks a plain library
     * submission, which keeps fail-fast judging and never persists a contest score.
     */
    private record ContestScoring(ContestScoringMode mode, int problemScore, boolean contest) {
        private static ContestScoring library() {
            return new ContestScoring(null, 1, false);
        }

        /**
         * Score persisted for a submission that did not fully pass. Contest IOI rows
         * are written by {@code judgeAllCases}, so only ICPC records a zero here; API
         * submissions keep null because the library has no contest score column.
         */
        private Integer failureScore() {
            return contest ? 0 : null;
        }
    }
}
