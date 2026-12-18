package com.example.problem.service.impl;

import com.example.common.judge.CaseFiles;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.judge.OutputComparator;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.AiCandidateValidationStatus;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ExecutionLimits;
import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.ExecutionRequestException;
import com.example.clients.judge.SandboxSlots;
import com.example.problem.mapper.AiTestInputCandidateMapper;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ReferenceSolutionService;
import com.example.problem.service.TestCaseIndexAllocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class ReferenceSolutionServiceImpl implements ReferenceSolutionService {
    private static final Logger log = LoggerFactory.getLogger(ReferenceSolutionServiceImpl.class);

    private final ProblemSolutionMapper solutionMapper;
    private final ProblemMapper problemMapper;
    private final TestCaseMapper testCaseMapper;
    private final AiTestInputCandidateMapper candidateMapper;
    private final ProblemService problemService;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots slots;
    private final TestCaseIndexAllocator testCaseIndexAllocator;
    private final com.example.problem.domain.change.ProblemEvaluationChanges changes;
    private final OutputComparator comparator = new OutputComparator();

    public ReferenceSolutionServiceImpl(
            ProblemSolutionMapper solutionMapper,
            ProblemMapper problemMapper,
            TestCaseMapper testCaseMapper,
            AiTestInputCandidateMapper candidateMapper,
            ProblemService problemService,
            SandboxExecutionService sandbox,
            SandboxSlots slots,
            TestCaseIndexAllocator testCaseIndexAllocator,
            com.example.problem.domain.change.ProblemEvaluationChanges changes
    ) {
        this.solutionMapper = solutionMapper;
        this.problemMapper = problemMapper;
        this.testCaseMapper = testCaseMapper;
        this.candidateMapper = candidateMapper;
        this.problemService = problemService;
        this.sandbox = sandbox;
        this.slots = slots;
        this.testCaseIndexAllocator = testCaseIndexAllocator;
        this.changes=changes;
    }

    @Override
    public List<ExpectedOutput> deriveExpectedOutputs(
            ProblemEntity problem,
            List<AiTestInputCandidateEntity> candidates
    ) {
        List<ProblemSolutionEntity> solutions = activeSolutions(problem.getId());
        if (solutions.isEmpty()) {
            return candidates.stream()
                    .map(candidate -> failed(candidate, AiCandidateValidationStatus.SOLUTION_FAILED,
                            "No active reference solution is configured"))
                    .toList();
        }

        String fingerprint = fingerprint(solutions);
        String generationId = candidates.isEmpty() ? null : candidates.getFirst().getGenerationId();
        var attempt = SandboxExecutionService.ExecutionAttempt.verification(
                "reference-" + (generationId == null ? "problem-" + problem.getId() : generationId));
        List<SolutionRun> runs = new ArrayList<>();
        for (ProblemSolutionEntity solution : solutions) {
            try {
                runs.add(slots.call(() -> executeSolution(attempt, problem, solution, candidates)));
            } catch (ExecutionRequestException ex) {
                log.warn("Reference verification failed: task={}, execution={}, reason={}, remoteState={}",
                        attempt.taskId(), ex.getCall().executionId(), ex.getReason(), ex.getRemoteState());
                runs.add(SolutionRun.failed(ex.getRemoteState() == ExecutionRequestException.RemoteState.UNKNOWN
                        ? "Reference solution remote state is unknown" : "Reference solution execution failed"));
            } catch (Exception ex) {
                log.error("Reference solution execution failed for problem {} solution {}",
                        problem.getProblemKey(), solution.getId(), ex);
                runs.add(SolutionRun.failed("Reference solution execution failed"));
            }
        }
        return candidates.stream()
                .map(candidate -> summarize(candidate, runs, fingerprint))
                .toList();
    }

    @Override
    public GeneratedExpectedOutput generateExpectedOutput(ProblemEntity problem, String inputData) {
        AiTestInputCandidateEntity candidate = new AiTestInputCandidateEntity();
        candidate.setId("manual-test-case");
        candidate.setCandidateIndex(0);
        candidate.setInputData(TestCaseInputNormalizer.normalizeLineEndings(inputData));

        ExpectedOutput output = deriveExpectedOutputs(problem, List.of(candidate)).getFirst();
        boolean ready = AiCandidateValidationStatus.READY.name().equals(output.validationStatus());
        return new GeneratedExpectedOutput(
                ready, output.expectedOutput(), output.oracleFingerprint(), output.validationStatus(),
                output.solutionAgreement(), output.detail()
        );
    }

    @Override
    public ReferenceValidationResult validateExpectedOutput(
            ProblemEntity problem,
            String inputData,
            String expectedOutput
    ) {
        GeneratedExpectedOutput output = generateExpectedOutput(problem, inputData);
        if (!output.ready()) {
            return new ReferenceValidationResult(false, output.oracleFingerprint(),
                    output.status(), output.detail());
        }
        if (!comparator.matches(output.expectedOutput(), expectedOutput)) {
            return new ReferenceValidationResult(false, output.oracleFingerprint(),
                    "EXPECTED_OUTPUT_MISMATCH", "Expected output does not match the active reference solution");
        }
        return new ReferenceValidationResult(true, output.oracleFingerprint(),
                output.status(), "Expected output matches the active reference solution");
    }

    @Override
    public String activeSolutionFingerprint(Long problemId) {
        return fingerprint(activeSolutions(problemId));
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @Override
    public com.example.pojo.vo.PromoteAiTestInputVO promote(
            String generationId,
            ProblemEntity problem,
            List<AiTestInputCandidateEntity> candidates,
            String operationId
    ) {
        if (candidates == null || candidates.isEmpty()) {
            throw new BusinessException(400, "candidateIds is required");
        }
        if (problemMapper.lockById(problem.getId())==null) throw new BusinessException(404,"Problem not found");
        var intent=changes.request(problem.getId(),"PROMOTE_AI",operationId,List.of(generationId,candidates.stream().map(AiTestInputCandidateEntity::getId).toList()));
        var replay=changes.replay(problem.getId(),intent,com.example.pojo.vo.PromoteAiTestInputVO.class);
        if (replay!=null) {
            replay.setPromotedCount(replay.getOperation().effective() ? replay.getCaseIndexes().size() : 0);
            return replay;
        }
        problemService.lockProblemForUpdate(problem.getProblemKey());
        String currentFingerprint = activeSolutionFingerprint(problem.getId());
        if (currentFingerprint.isBlank()) {
            throw new BusinessException(409, "No active reference solution is configured");
        }

        Set<String> knownInputs = new HashSet<>();
        List<TestCaseEntity> existingCases = problemService.listTestCases(problem.getId());
        for (TestCaseEntity testCase : existingCases) {
            knownInputs.add(CaseFiles.hash(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(CaseFiles.input(testCase))));
        }
        for (AiTestInputCandidateEntity candidate : candidates) {
            if (!AiCandidateValidationStatus.READY.name().equals(candidate.getValidationStatus())
                    || candidate.getExpectedOutput() == null
                    || !currentFingerprint.equals(candidate.getOracleFingerprint())) {
                throw new BusinessException(409,
                        "Candidate validation is stale; regenerate it with the active reference solutions");
            }
            if (candidate.getReviewedAt() == null || candidate.getReviewedBy() == null) {
                throw new BusinessException(422, "Candidate must be reviewed by a teacher before promotion");
            }
            if (!knownInputs.add(CaseFiles.hash(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(candidate.getInputData())))) {
                throw new BusinessException(409, "Candidate duplicates an existing or selected judge case");
            }
        }

        List<Integer> indexes = testCaseIndexAllocator.allocate(problem.getId(), candidates.size());
        LocalDateTime now = LocalDateTime.now();
        var targetCases=new ArrayList<>(existingCases);
        var promotions=new ArrayList<com.example.problem.domain.change.EvaluationChangePlan.Promotion>();
        for (int i = 0; i < candidates.size(); i++) {
            AiTestInputCandidateEntity candidate = candidates.get(i);
            int caseIndex = indexes.get(i);
            TestCaseEntity testCase = new TestCaseEntity();
            testCase.setProblemId(problem.getId());
            testCase.setCaseIndex(caseIndex);
            testCase.setInputData(CaseFiles.store(TestCaseInputNormalizer.normalizeLineEndings(candidate.getInputData()), CaseFiles.INPUT));
            testCase.setExpectedOutput(CaseFiles.store(TestCaseInputNormalizer.normalizeLineEndings(candidate.getExpectedOutput()), CaseFiles.OUTPUT));
            testCase.setSample(false);
            testCase.setCreatedAt(now);
            targetCases.add(testCase);
            promotions.add(new com.example.problem.domain.change.EvaluationChangePlan.Promotion(candidate.getId(),caseIndex));
        }
        var operation=changes.stagePlan(problem,"PROMOTE_AI",new com.example.problem.domain.change.EvaluationChangePlan(
                targetCases,activeSolutions(problem.getId()).stream().map(ProblemSolutionEntity::getId).toList(),promotions),intent);
        var result=new com.example.pojo.vo.PromoteAiTestInputVO(operation.effective() ? indexes.size() : 0,indexes);
        result.setOperation(operation);
        return changes.remember(intent,result);
    }

    private SolutionRun executeSolution(
            SandboxExecutionService.ExecutionAttempt attempt,
            ProblemEntity problem,
            ProblemSolutionEntity solution,
            List<AiTestInputCandidateEntity> candidates
    ) {
        Language language = Language.valueOf(solution.getLanguage());
        SandboxExecutionService.Compilation compilation = sandbox.compile(
                attempt,
                language,
                solution.getSourceCode()
        );
        if (!compilation.success()) {
            return SolutionRun.failed("Reference solution failed to compile");
        }

        Map<String, CandidateRun> outputs = new LinkedHashMap<>();
        var limits = ExecutionLimits.forLanguage(language, problem.getTimeLimitMs(), problem.getMemoryLimitMb());
        for (AiTestInputCandidateEntity candidate : candidates) {
            SandboxExecutionService.RunResult run = sandbox.run(
                    attempt,
                    compilation.program(),
                    candidate.getInputData(),
                    limits.timeLimitMs(),
                    limits.memoryLimitMb()
            );
            outputs.put(candidate.getId(), validateRun(run));
        }
        return new SolutionRun(outputs, null);
    }

    private CandidateRun validateRun(SandboxExecutionService.RunResult run) {
        if (!run.trustedMetrics()) return CandidateRun.failed("Sandbox result was unavailable");
        if (run.outputExceeded()) return CandidateRun.failed("Reference solution output exceeded the limit");
        if (run.timedOut()) return CandidateRun.failed("Reference solution exceeded the time limit");
        if (run.memoryExceeded()) return CandidateRun.failed("Reference solution exceeded the memory limit");
        if (run.exitCode() != 0) return CandidateRun.failed("Reference solution failed to run");
        return CandidateRun.success(run.stdout());
    }

    private ExpectedOutput summarize(
            AiTestInputCandidateEntity candidate,
            List<SolutionRun> runs,
            String fingerprint
    ) {
        for (SolutionRun run : runs) {
            if (run.globalFailure() != null) {
                return failed(candidate, AiCandidateValidationStatus.SOLUTION_FAILED, run.globalFailure());
            }
        }
        List<CandidateRun> candidateRuns = runs.stream()
                .map(run -> run.outputs().get(candidate.getId()))
                .filter(Objects::nonNull)
                .toList();
        if (candidateRuns.size() != runs.size() || candidateRuns.stream().anyMatch(item -> item.failure() != null)) {
            String reason = candidateRuns.stream()
                    .map(CandidateRun::failure)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse("Reference solution did not produce an output");
            return failed(candidate, AiCandidateValidationStatus.SOLUTION_FAILED, reason);
        }
        String expected = candidateRuns.getFirst().output();
        if (candidateRuns.stream().anyMatch(item -> !comparator.matches(item.output(), expected))) {
            return new ExpectedOutput(
                    candidate.getId(), null,
                    AiCandidateValidationStatus.SOLUTION_DISAGREEMENT.name(),
                    "DISAGREED", fingerprint,
                    "Active reference solutions produced different outputs"
            );
        }
        return new ExpectedOutput(
                candidate.getId(), expected, AiCandidateValidationStatus.READY.name(),
                runs.size() == 1 ? "SINGLE" : "AGREED", fingerprint,
                "Reference solution output is ready for teacher review"
        );
    }

    private ExpectedOutput failed(
            AiTestInputCandidateEntity candidate,
            AiCandidateValidationStatus status,
            String detail
    ) {
        return new ExpectedOutput(candidate.getId(), null, status.name(), null, null, detail);
    }

    private List<ProblemSolutionEntity> activeSolutions(Long problemId) {
        return solutionMapper.selectList(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                .eq(ProblemSolutionEntity::getProblemId, problemId)
                .eq(ProblemSolutionEntity::getActive, true)
                .orderByAsc(ProblemSolutionEntity::getLanguage)
                .orderByAsc(ProblemSolutionEntity::getId));
    }

    private String fingerprint(List<ProblemSolutionEntity> solutions) {
        if (solutions.isEmpty()) return "";
        StringBuilder value = new StringBuilder();
        solutions.forEach(solution -> value
                .append(solution.getLanguage()).append(':')
                .append(solution.getVersion()).append(':')
                .append(sha256(solution.getSourceCode())).append('|'));
        return sha256(value.toString());
    }

    private String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private record CandidateRun(String output, String failure) {
        private static CandidateRun success(String output) {
            return new CandidateRun(output, null);
        }

        private static CandidateRun failed(String detail) {
            return new CandidateRun(null, detail);
        }
    }

    private record SolutionRun(Map<String, CandidateRun> outputs, String globalFailure) {
        private static SolutionRun failed(String detail) {
            return new SolutionRun(Map.of(), detail);
        }
    }
}
