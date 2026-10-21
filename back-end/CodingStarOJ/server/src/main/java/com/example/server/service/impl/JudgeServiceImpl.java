package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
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
import com.example.server.judge.remote.SandboxSlots;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.JudgeService;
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
    private static final String SYSTEM_ERROR_MESSAGE = "System error, please contact a teacher";

    private final SubmissionMapper submissionMapper;
    private final SubmissionCaseMapper submissionCaseMapper;
    private final ProblemService problemService;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots slots;
    private final ContestMapper contestMapper;
    private final ContestProblemMapper contestProblemMapper;
    private final ProblemEvaluationDirectory evaluations;

    public JudgeServiceImpl(
            SubmissionMapper submissionMapper,
            SubmissionCaseMapper submissionCaseMapper,
            ProblemService problemService,
            SandboxExecutionService sandbox,
            SandboxSlots slots,
            ContestMapper contestMapper,
            ContestProblemMapper contestProblemMapper,
            ProblemEvaluationDirectory evaluations
    ) {
        this.submissionMapper = submissionMapper;
        this.submissionCaseMapper = submissionCaseMapper;
        this.problemService = problemService;
        this.sandbox = sandbox;
        this.slots = slots;
        this.contestMapper = contestMapper;
        this.contestProblemMapper = contestProblemMapper;
        this.evaluations = evaluations;
    }

    @Override
    public void judge(Long submissionId) {
        SubmissionEntity queued = submissionMapper.selectById(submissionId);
        // The failure-close write is fenced by the round this task owned when it was picked up,
        // so a rejudge that took the row over in the meantime is never clobbered by this run.
        long ownedRound = queued == null ? 0L : currentSubmissionRound(queued);
        try {
            slots.run(() -> judgeInSlot(submissionId));
        } catch (Exception ex) {
            log.error("Judge run failed for submission {}", submissionId, ex);
            finishSystemError(submissionId, ownedRound);
        }
    }

    private void finishSystemError(Long submissionId, long round) {
        // A failed run must still leave a score behind: null would make the scoreboard
        // treat the row as still being judged and show "待判" forever.
        SubmissionEntity current = submissionMapper.selectById(submissionId);
        if (current == null || currentSubmissionRound(current) != round) return;
        Integer score = current.getContestId() != null ? Integer.valueOf(0) : null;
        finish(submissionId, round, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR, null,
                SYSTEM_ERROR_MESSAGE, score);
    }

    /** Round owned by this judge task; a null column counts as the initial round 0. */
    private static long currentSubmissionRound(SubmissionEntity submission) {
        return submission.getRejudgeRound() == null ? 0L : submission.getRejudgeRound();
    }

    private void judgeInSlot(Long submissionId) {
        SubmissionEntity submission = submissionMapper.selectById(submissionId);
        if (submission == null || !SubmissionStatus.QUEUED.name().equals(submission.getStatus())) return;
        // Snapshot the rejudge round we are judging for. Every write below is fenced by it,
        // so a concurrent rejudge that bumps the round makes this whole run a no-op.
        long round = currentSubmissionRound(submission);

        ProblemEntity problem;
        List<TestCaseEntity> cases;
        if (submission.getContestId() == null) {
            if (submission.getEvaluationVersion() == null) {
                finish(submissionId, round, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR, null,
                        "Legacy submission has no fixed evaluation basis; submit again", null);
                return;
            }
            var bound = evaluations.getEvaluation(submission.getEvaluationVersion());
            var data = bound.data();
            if (!submission.getEvaluationVersion().equals(bound.evaluationVersion())
                    || !Objects.equals(submission.getProblemId(), data.problem().problemId())
                    || !submission.getProblemKey().equals(data.problem().problemKey())
                    || !data.problem().supportedLanguages().contains(Language.valueOf(submission.getLanguage()))
                    || !EvaluationScoringPolicy.LIBRARY_FAIL_FAST_V1.name().equals(submission.getEvaluationScoringPolicy())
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
            // Contest admission and versioned rejudge migrate in their own later tickets.
            problem = problemService.getProblemEntityIncludingArchived(submission.getProblemKey());
            cases = problemService.listTestCases(problem.getId());
        }
        ContestScoring scoring = resolveScoring(submission);
        if (!updateSubmission(submissionId, round, SubmissionStatus.COMPILING, Verdict.PENDING,
                null, null, LocalDateTime.now(), null, null)) {
            return;
        }

        SandboxExecutionService.Compilation compilation = sandbox.compile(
                "submission-" + submissionId,
                Language.valueOf(submission.getLanguage()),
                submission.getSourceCode()
        );
        if (!compilation.success()) {
            finish(submissionId, round, SubmissionStatus.FINISHED, Verdict.COMPILE_ERROR,
                    compilation.diagnostics(), compilation.message(), scoring.failureScore());
            return;
        }
        if (cases.isEmpty()) {
            finish(submissionId, round, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR,
                    null, "No test cases are configured", scoring.failureScore());
            return;
        }
        List<TestCaseEntity> scoredHiddenCases = hiddenCases(cases);
        if (scoring.contest() && scoredHiddenCases.isEmpty()) {
            finish(submissionId, round, SubmissionStatus.FAILED, Verdict.SYSTEM_ERROR,
                    null, "No hidden test cases are configured", scoring.failureScore());
            return;
        }
        List<TestCaseEntity> scoredCases = scoring.mode() == ContestScoringMode.IOI ? scoredHiddenCases : cases;

        if (!updateSubmission(submissionId, round, SubmissionStatus.RUNNING, Verdict.PENDING,
                null, null, null, null, null)) {
            return;
        }
        if (scoring.mode() == ContestScoringMode.IOI) {
            judgeAllCases(submissionId, round, problem, scoredCases, compilation.program(), scoring.problemScore());
        } else {
            judgeFailFast(submissionId, round, problem, cases, compilation.program(), scoring);
        }
    }

    /**
     * Resolves how the submission is scored. A null mode means a plain library submission,
     * which keeps the historical fail-fast behaviour and stores no score at all.
     */
    private ContestScoring resolveScoring(SubmissionEntity submission) {
        if (submission.getContestId() == null) return ContestScoring.library();
        ContestEntity contest = contestMapper.selectById(submission.getContestId());
        ContestScoringMode mode = contest == null ? null : ContestScoringMode.from(contest.getScoringMode());
        int problemScore = 100;
        ContestProblemEntity link = contestProblemMapper.selectOne(
                Wrappers.<ContestProblemEntity>lambdaQuery()
                        .eq(ContestProblemEntity::getContestId, submission.getContestId())
                        .eq(ContestProblemEntity::getProblemId, submission.getProblemId())
        );
        if (link != null && link.getScore() != null && link.getScore() > 0) {
            problemScore = link.getScore();
        }
        if (mode == null) {
            log.warn("Unknown scoring mode for contest {}, falling back to fail-fast", submission.getContestId());
            return new ContestScoring(null, problemScore, true);
        }
        return new ContestScoring(mode, problemScore, true);
    }

    /** ICPC and library submissions: stop at the first case that is not accepted. */
    private void judgeFailFast(
            Long submissionId,
            long round,
            ProblemEntity problem,
            List<TestCaseEntity> cases,
            SandboxExecutionService.CompiledProgram program,
            ContestScoring scoring
    ) {
        for (TestCaseEntity testCase : cases) {
            CaseDecision decision = runCase(submissionId, problem, testCase, program);
            if (decision.status() != CaseStatus.ACCEPTED) {
                finish(submissionId, round, SubmissionStatus.FINISHED, decision.verdict(), null,
                        decision.message(), scoring.failureScore());
                return;
            }
        }
        // ICPC does not rank by score, so a fully accepted submission stores the placeholder 1;
        // library submissions use the same marker so solved-count statistics stay uniform.
        finish(submissionId, round, SubmissionStatus.FINISHED, Verdict.ACCEPTED, null, "Accepted", 1);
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
            Long submissionId,
            long round,
            ProblemEntity problem,
            List<TestCaseEntity> cases,
            SandboxExecutionService.CompiledProgram program,
            int problemScore
    ) {
        int accepted = 0;
        Verdict finalVerdict = Verdict.ACCEPTED;
        String finalMessage = "Accepted";
        for (TestCaseEntity testCase : cases) {
            CaseDecision decision = runCase(submissionId, problem, testCase, program);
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
        finish(submissionId, round, SubmissionStatus.FINISHED, finalVerdict, null, finalMessage, score);
    }

    /** IOI partial score: floor(problemScore * accepted / total) with long multiplication. */
    static int ioiPartialScore(int problemScore, int accepted, int totalCases) {
        if (totalCases <= 0) return 0;
        return (int) ((long) problemScore * accepted / totalCases);
    }

    private CaseDecision runCase(
            Long submissionId,
            ProblemEntity problem,
            TestCaseEntity testCase,
            SandboxExecutionService.CompiledProgram program
    ) {
        SandboxExecutionService.RunResult run = sandbox.run(
                "submission-" + submissionId + "-case-" + testCase.getCaseIndex(),
                program,
                testCase.getInputData(),
                problem.getTimeLimitMs(),
                problem.getMemoryLimitMb()
        );
        CaseDecision decision = decide(testCase, run);
        insertCase(submissionId, testCase, decision, run);
        return decision;
    }

    private CaseDecision decide(TestCaseEntity testCase, SandboxExecutionService.RunResult run) {
        if (!run.trustedMetrics()) {
            return new CaseDecision(CaseStatus.SYSTEM_ERROR, Verdict.SYSTEM_ERROR, SYSTEM_ERROR_MESSAGE);
        }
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

    private void insertCase(
            Long submissionId,
            TestCaseEntity testCase,
            CaseDecision decision,
            SandboxExecutionService.RunResult run
    ) {
        SubmissionCaseEntity entity = new SubmissionCaseEntity();
        entity.setSubmissionId(submissionId);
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
        submissionCaseMapper.insert(entity);
    }

    private void finish(
            Long id,
            Long round,
            SubmissionStatus status,
            Verdict verdict,
            String compileOutput,
            String runtimeMessage,
            Integer score
    ) {
        updateSubmission(id, round, status, verdict, compileOutput, runtimeMessage, null,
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
            Long id,
            Long round,
            SubmissionStatus status,
            Verdict verdict,
            String compileOutput,
            String runtimeMessage,
            LocalDateTime startedAt,
            LocalDateTime finishedAt,
            Integer score
    ) {
        var update = Wrappers.<SubmissionEntity>lambdaUpdate()
                .eq(SubmissionEntity::getId, id)
                .eq(SubmissionEntity::getRejudgeRound, round)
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
        // Terminal writes (FINISHED/FAILED + verdict + score + finished_at + score_computed_at)
        // are one statement on purpose: there is no observable half-finished final state.
        int updated = submissionMapper.update(update);
        if (updated == 0) {
            log.warn("Submission {} moved on to a newer rejudge round than {}; discarding this run",
                    id, round);
            return false;
        }
        return true;
    }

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
