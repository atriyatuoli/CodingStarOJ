package com.example.problem.domain;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.coach.CoachRunPermission;
import com.example.common.judge.OutputComparator;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.clients.judge.SandboxSlots;
import com.example.clients.submission.RemoteSubmissionFactsDirectory;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.coach.CoachSubmission;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ExecutionLimits;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import java.util.Objects;
import java.util.List;
import java.util.concurrent.Semaphore;
import com.example.problem.domain.CoachProblemController.Candidate;
import com.example.problem.domain.CoachProblemController.Verification;

@Service
@RequiredArgsConstructor
public class CoachProblemService {
    private final ProblemMapper problems;
    private final ProblemService catalog;
    private final ContestVisibilityService visibility;
    private final TestCaseMapper cases;
    private final ProblemSolutionMapper solutions;
    private final RemoteSubmissionFactsDirectory submissions;
    private final LocalProblemEvaluationDirectory evaluations;
    private final com.example.problem.service.AiProblemGenerationService generatedProblems;
    private final SandboxSlots slots;
    private final SandboxExecutionService sandbox;
    private final CoachRunAuthority authority;
    private final Semaphore coachRuns = new Semaphore(1);
    private final OutputComparator comparator = new OutputComparator();

    public List<CoachProblemController.AssignmentProblem> assignmentTargets(List<Long> ids) {
        var ready = solutions.selectList(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                        .select(ProblemSolutionEntity::getProblemId)
                        .in(ProblemSolutionEntity::getProblemId, ids)
                        .eq(ProblemSolutionEntity::getActive, true))
                .stream().map(ProblemSolutionEntity::getProblemId).distinct().toList();
        if (ready.isEmpty()) return List.of();
        var published = problems.selectList(Wrappers.<ProblemEntity>lambdaQuery()
                        .select(ProblemEntity::getId, ProblemEntity::getProblemKey, ProblemEntity::getTitle,
                                ProblemEntity::getPublicationStatus, ProblemEntity::getArchived)
                        .in(ProblemEntity::getId, ready).orderByAsc(ProblemEntity::getId))
                .stream().filter(catalog::isPublished).toList();
        if (published.isEmpty()) return List.of();
        var hidden = visibility.hiddenProblemIds(published.stream().map(ProblemEntity::getId).toList());
        return published.stream().filter(problem -> !hidden.contains(problem.getId()))
                .map(problem -> new CoachProblemController.AssignmentProblem(
                        problem.getId(), problem.getProblemKey(), problem.getTitle()))
                .toList();
    }

    public CoachProblemController.Topic topic(String key) {
        var problem = problems.selectOne(Wrappers.<ProblemEntity>lambdaQuery().eq(ProblemEntity::getProblemKey, key));
        if (!catalog.isPublished(problem)) throw new BusinessException(404, "COACH_PROBLEM_UNAVAILABLE");
        visibility.requireVisibleToStudent(problem);
        return new CoachProblemController.Topic(problem.getId(), publicStatement(problem));
    }

    public CoachProblemController.Statement statement(Long problemId) {
        var problem = visibleProblem(problemId);
        return new CoachProblemController.Statement(publicStatement(problem), distanceVersion(problem));
    }

    private String distanceVersion(ProblemEntity problem) {
        if (!"最近的两个最小值".equals(problem.getTitle())
                || !"给定长度为 n 的正整数数组，保证全局最小值至少出现两次。求两个全局最小值所在下标的最短距离。第一行输入 n（2 ≤ n ≤ 200000），第二行输入 n 个空格分隔的整数（1 至 1000000000）。输出一个整数，表示最短距离。".equals(problem.getStatementContent())) return null;
        try {
            return evaluations.capture(problem.getProblemKey()).evaluationVersion();
        } catch (BusinessException unavailable) {
            return null;
        }
    }

    private String publicStatement(ProblemEntity problem) {
        var problemId = problem.getId();
        var body = new StringBuilder(problem.getTitle()).append('\n');
        if (StringUtils.hasText(problem.getStatementContent())) {
            body.append(problem.getStatementContent());
        } else {
            body.append(String.join("\n", problem.getDescription(), problem.getInputDescription(),
                    problem.getOutputDescription(), problem.getConstraintsText()));
        }
        var samples = cases.selectList(Wrappers.<TestCaseEntity>lambdaQuery()
                .eq(TestCaseEntity::getProblemId, problemId).eq(TestCaseEntity::getSample, true)
                .orderByAsc(TestCaseEntity::getCaseIndex));
        if (samples.isEmpty()) {
            appendSample(body, problem.getSampleInput(), problem.getSampleOutput());
        } else {
            samples.forEach(sample -> appendSample(body, sample.getInputData(), sample.getExpectedOutput()));
        }
        return body.toString();
    }

    private void appendSample(StringBuilder body, String input, String output) {
        body.append("\n样例输入\n").append(input).append("\n样例输出\n").append(output);
    }

    private ProblemEntity visibleProblem(Long problemId) {
        var problem = problems.selectById(problemId);
        if (!catalog.isPublished(problem) || !catalog.hasActiveReferenceSolution(problemId)) {
            throw new BusinessException(404, "COACH_PROBLEM_UNAVAILABLE");
        }
        visibility.requireVisibleToStudent(problem);
        return problem;
    }

    public Verification verify(Long problemId, Candidate candidate) {
        String input = TestCaseInputNormalizer.normalizeLineEndings(candidate.input());
        if (TestCaseInputNormalizer.utf8Length(candidate.input()) > 1024 || input.lines().limit(17).count() > 16
                || input.codePoints().anyMatch(ch -> Character.isISOControl(ch) && ch != '\n' && ch != '\t')) {
            throw new BusinessException(400, "COACH_INPUT_INVALID");
        }
        if (!coachRuns.tryAcquire()) throw new BusinessException(429, "COACH_RUN_BUSY");
        try {
            return slots.tryCall(() -> verifyWithSlot(problemId, candidate, input))
                    .orElseThrow(() -> new BusinessException(429, "COACH_RUN_BUSY"));
        } catch (BusinessException error) {
            throw error;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new BusinessException(503, "COACH_VERIFICATION_UNAVAILABLE");
        } catch (Exception error) {
            // Execution state can be unknown. The caller receives no partial observations.
            throw new BusinessException(503, "COACH_VERIFICATION_UNAVAILABLE");
        } finally {
            coachRuns.release();
        }
    }

    private Verification verifyWithSlot(Long problemId, Candidate candidate, String input) {
        var submission = submissions.coachSubmission(candidate.submissionId(), candidate.userId());
        if (!problemId.equals(submission.problemId())) throw new BusinessException(404, "COACH_SUBMISSION_UNAVAILABLE");
        var problem = visibleProblem(problemId);
        var evaluation = boundEvaluation(submission);
        var proof = legalityProof(problem, evaluation, input);
        var permission = CoachRunPermission.forInput(candidate.taskId(), candidate.userId(), candidate.submissionId(),
                problemId, submission.evaluationVersion(), candidate.input());
        Runnable authorize = () -> {
            var fresh = submissions.coachSubmission(candidate.submissionId(), candidate.userId());
            if (!submission.equals(fresh)) throw new BusinessException(409, "COACH_SUBMISSION_CHANGED");
            visibleProblem(problemId);
            authority.require(permission);
        };
        var attempt = SandboxExecutionService.ExecutionAttempt.verification("coach-" + candidate.taskId());
        var result = compare(submission, problem, evaluation, proof, input, attempt, authorize);
        authorize.run();
        if (result.expectedOutput() != null && !proof.equals(legalityProof(problem, evaluation, input))) {
            return unverified(result.actualOutput());
        }
        return result;
    }

    private ProblemEvaluationVO boundEvaluation(CoachSubmission submission) {
        if (submission.evaluationVersion() == null) return null;
        try {
            var snapshot = evaluations.getEvaluation(submission.evaluationVersion());
            return submission.problemId().equals(snapshot.data().problem().problemId()) ? snapshot : null;
        } catch (BusinessException error) {
            if (error.getCode() == 404 || error.getCode() == 503) return null;
            throw error;
        }
    }

    private record LegalityProof(boolean prevalidated, String validator) {
        @Override public String toString() { return "LegalityProof"; }
    }

    private LegalityProof legalityProof(ProblemEntity problem, ProblemEvaluationVO snapshot, String input) {
        if (snapshot == null) return null;
        boolean boundSample = snapshot.data().cases().stream().filter(item -> item.sample())
                .anyMatch(item -> input.equals(TestCaseInputNormalizer.normalizeLineEndings(item.inputData())));
        if (boundSample) {
            var publicSamples = cases.selectList(Wrappers.<TestCaseEntity>lambdaQuery()
                    .select(TestCaseEntity::getInputData).eq(TestCaseEntity::getProblemId, problem.getId())
                    .eq(TestCaseEntity::getSample, true));
            if (publicSamples.stream().anyMatch(item -> input.equals(TestCaseInputNormalizer.normalizeLineEndings(item.getInputData()))))
                return new LegalityProof(true, null);
        }
        if (com.example.common.coach.DistancePractice.INPUTS.contains(input)
                && snapshot.evaluationVersion().equals(distanceVersion(visibleProblem(problem.getId()))))
            return new LegalityProof(true, null);
        String validator = generatedProblems.approvedInputValidator(problem.getId(), problem.getProblemKey());
        if (validator != null && snapshot.evaluationVersion().equals(evaluations.capture(problem.getProblemKey()).evaluationVersion()))
            return new LegalityProof(false, validator);
        return null;
    }

    private Verification compare(CoachSubmission student, ProblemEntity problem, ProblemEvaluationVO snapshot,
                                 LegalityProof proof, String input, SandboxExecutionService.ExecutionAttempt attempt,
                                 Runnable authorize) {
        ExecutionLimits studentLimits = coachLimits(student.language(), problem, snapshot);
        var execution = run(attempt, student.language(), student.sourceCode(), input, studentLimits, authorize);
        String actual = execution.output();
        if (actual == null) return new Verification(null, null, false, execution.message());
        if (proof == null) return unverified(actual);
        if (!proof.prevalidated() && run(attempt, Language.CPP17, proof.validator(), input,
                coachLimits(Language.CPP17, problem, snapshot), authorize).output() == null)
            return unverified(actual);
        String expected = null;
        for (var reference : snapshot.data().referenceSolutions()) {
            var solution = solutions.selectById(reference.solutionId());
            if (solution == null || !student.problemId().equals(solution.getProblemId())
                    || !Objects.equals(solution.getVersion(), reference.version())
                    || !reference.language().equals(solution.getLanguage())) {
                return unverified(actual);
            }
            Language language = Language.valueOf(reference.language());
            String output = run(attempt, language, solution.getSourceCode(),
                    input, coachLimits(language, problem, snapshot), authorize).output();
            if (output == null || (expected != null && !comparator.matches(output, expected))) return unverified(actual);
            if (expected == null) expected = output;
        }
        if (expected == null) return unverified(actual);
        boolean different = !comparator.matches(actual, expected);
        return new Verification(actual, expected, different, different ? "该输入下，程序输出与标程不同。" : "该输入下，两份输出一致。");
    }

    private ExecutionLimits coachLimits(Language language, ProblemEntity problem, ProblemEvaluationVO snapshot) {
        var limits = snapshot == null
                ? ExecutionLimits.forLanguage(language, problem.getTimeLimitMs(), problem.getMemoryLimitMb())
                : snapshot.data().limitsFor(language);
        return new ExecutionLimits(Math.min(2000, limits.timeLimitMs()), Math.min(256, limits.memoryLimitMb()));
    }

    private record Execution(String output, String message) {
        @Override public String toString() { return "Execution"; }
    }

    private Execution run(SandboxExecutionService.ExecutionAttempt attempt, Language language, String source,
                       String input, ExecutionLimits limits, Runnable authorize) {
        try {
            authorize.run();
            var compilation = sandbox.compile(attempt, language, source);
            if (!compilation.success() || compilation.program() == null) return new Execution(null, "编译未成功。");
            authorize.run();
            var run = sandbox.run(attempt, compilation.program(), input, limits.timeLimitMs(), limits.memoryLimitMb());
            if (!run.trustedMetrics()) return new Execution(null, "沙箱未返回可信的运行状态。");
            if (run.timedOut()) return new Execution(null, "程序超过本次运行的时间限制。");
            if (run.memoryExceeded()) return new Execution(null, "程序超过本次运行的内存限制。");
            if (run.outputExceeded() || TestCaseInputNormalizer.utf8Length(run.stdout()) > 4096)
                return new Execution(null, "程序超过本次运行的输出限制。");
            if (run.exitCode() != 0 || run.signal() != 0 || run.stdout() == null)
                return new Execution(null, "程序运行异常。");
            return new Execution(run.stdout(), null);
        } catch (com.example.clients.judge.ExecutionRequestException unavailable) {
            return new Execution(null, "沙箱执行状态未知。");
        }
    }

    private Verification unverified(String actual) {
        return new Verification(actual, null, false, "已运行学生程序，当前输入或标程结果未通过核验。");
    }
}
