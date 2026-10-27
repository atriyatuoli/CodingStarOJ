package com.example.problem.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.judge.OutputComparator;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.dto.SaveProblemSolutionDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ProblemSolutionVO;
import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.ExecutionRequestException;
import com.example.clients.judge.SandboxSlots;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ProblemSolutionService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class ProblemSolutionServiceImpl implements ProblemSolutionService {
    private final ProblemSolutionMapper solutionMapper;
    private final ProblemMapper problemMapper;
    private final TestCaseMapper testCaseMapper;
    private final ProblemService problemService;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots slots;
    private final JudgeProperties properties;
    private final TransactionTemplate transactions;
    private final ContestVisibilityService contestVisibilityService;
    private final com.example.problem.domain.change.ProblemEvaluationChanges changes;
    private final OutputComparator comparator = new OutputComparator();

    public ProblemSolutionServiceImpl(
            ProblemSolutionMapper solutionMapper,
            ProblemMapper problemMapper,
            TestCaseMapper testCaseMapper,
            ProblemService problemService,
            SandboxExecutionService sandbox,
            SandboxSlots slots,
            JudgeProperties properties,
            TransactionTemplate transactions,
            ContestVisibilityService contestVisibilityService,
            com.example.problem.domain.change.ProblemEvaluationChanges changes
    ) {
        this.solutionMapper = solutionMapper;
        this.problemMapper = problemMapper;
        this.testCaseMapper = testCaseMapper;
        this.problemService = problemService;
        this.sandbox = sandbox;
        this.slots = slots;
        this.properties = properties;
        this.transactions = transactions;
        this.contestVisibilityService = contestVisibilityService;
        this.changes=changes;
    }

    @Override
    public List<ProblemSolutionVO> list(String problemKey) {
        ProblemEntity problem = problemService.getProblemEntity(problemKey);
        return solutionMapper.selectList(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                        .eq(ProblemSolutionEntity::getProblemId, problem.getId())
                        .orderByAsc(ProblemSolutionEntity::getLanguage)
                        .orderByDesc(ProblemSolutionEntity::getVersion))
                .stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    public ProblemSolutionVO save(String problemKey, SaveProblemSolutionDTO request) {
        validateRequest(request);
        ProblemEntity problem = problemService.getProblemEntity(problemKey);
        var intent=changes.request(problem.getId(),"ACTIVATE_SOLUTION",request.getOperationId(),List.of(request.getLanguage(),request.getSourceCode()));
        var replay=changes.replay(problem.getId(),intent,ProblemSolutionVO.class);
        if (replay!=null) return replay;
        if (!problemService.supports(problem, request.getLanguage())) {
            throw new BusinessException(400, "language is not supported by this problem");
        }

        List<TestCaseEntity> cases = problemService.listTestCases(problem.getId());
        String verifiedSnapshot = verificationFingerprint(problem, cases);
        boolean generateExpectedOutputs = !problemService.hasActiveReferenceSolution(problem.getId());
        VerificationResult verification = verify(
                problem, cases, request.getLanguage(), request.getSourceCode(), generateExpectedOutputs
        );

        ProblemSolutionVO saved = transactions.execute(status -> activateVerifiedSolution(
                problem, request, verifiedSnapshot, generateExpectedOutputs, verification.generatedOutputs(),intent
        ));
        if (saved == null) {
            throw new IllegalStateException("Solution transaction returned no result");
        }
        return saved;
    }

    private void validateRequest(SaveProblemSolutionDTO request) {
        if (request == null || request.getLanguage() == null) {
            throw new BusinessException(400, "language is required");
        }
        if (request.getSourceCode() == null || request.getSourceCode().isBlank()) {
            throw new BusinessException(400, "sourceCode is required");
        }
        if (request.getSourceCode().getBytes(StandardCharsets.UTF_8).length > properties.getMaxSourceBytes()) {
            throw new BusinessException(400, "sourceCode is too large");
        }
    }

    private VerificationResult verify(
            ProblemEntity problem,
            List<TestCaseEntity> cases,
            Language language,
            String sourceCode,
            boolean generateExpectedOutputs
    ) {
        try {
            return slots.call(() -> {
                var attempt = SandboxExecutionService.ExecutionAttempt.verification("solution-" + problem.getId());
                SandboxExecutionService.Compilation compilation = sandbox.compile(
                        attempt,
                        language,
                        sourceCode
                );
                if (!compilation.success()) {
                    String detail = compilation.diagnostics();
                    if (detail == null || detail.isBlank()) detail = compilation.message();
                    String suffix = detail == null || detail.isBlank()
                            ? ""
                            : ": " + detail.substring(0, Math.min(detail.length(), 2000));
                    throw new BusinessException(422, "Solution failed to compile" + suffix);
                }

                List<TestCaseEntity> sampleCases = cases.stream()
                        .filter(testCase -> Boolean.TRUE.equals(testCase.getSample()))
                        .toList();
                if (sampleCases.isEmpty()) {
                    // Legacy rows created before the explicit sample collection was
                    // introduced are still verified through the old problem fields.
                    runCase(attempt, problem, compilation.program(), "legacy-sample", "sample",
                            problem.getSampleInput(), problem.getSampleOutput(), true);
                } else {
                    ensureLegacySampleMirror(problem, sampleCases);
                    for (int index = 0; index < sampleCases.size(); index++) {
                        TestCaseEntity sample = sampleCases.get(index);
                        String executionName = "sample-" + sample.getCaseIndex();
                        runCase(attempt, problem, compilation.program(), executionName,
                                "sample #" + (index + 1),
                                sample.getInputData(), sample.getExpectedOutput(), true);
                    }
                }
                Map<Long, String> generatedOutputs = new LinkedHashMap<>();
                Set<Long> sampleIds = new HashSet<>(sampleCases.stream()
                        .map(TestCaseEntity::getId)
                        .filter(Objects::nonNull)
                        .toList());
                for (TestCaseEntity testCase : cases) {
                    if (sampleIds.contains(testCase.getId())
                            || (sampleIds.isEmpty() && Boolean.TRUE.equals(testCase.getSample()))) continue;
                    String output = runCase(
                            attempt, problem, compilation.program(), "judge-case-" + testCase.getCaseIndex(),
                            "judge case " + testCase.getCaseIndex(),
                            testCase.getInputData(), testCase.getExpectedOutput(), !generateExpectedOutputs
                    );
                    if (generateExpectedOutputs) generatedOutputs.put(testCase.getId(), output);
                }
                return new VerificationResult(generatedOutputs);
            });
        } catch (BusinessException ex) {
            throw ex;
        } catch (ExecutionRequestException ex) {
            throw new BusinessException(503, ex.getRemoteState() == ExecutionRequestException.RemoteState.UNKNOWN
                    ? "Judge sandbox remote state is unknown" : "Judge sandbox is unavailable");
        } catch (Exception ex) {
            throw new BusinessException(503, "Judge sandbox is unavailable");
        }
    }

    private String runCase(
            SandboxExecutionService.ExecutionAttempt attempt,
            ProblemEntity problem,
            SandboxExecutionService.CompiledProgram program,
            String executionName,
            String displayLocation,
            String input,
            String expectedOutput,
            boolean compareExpectedOutput
    ) {
        SandboxExecutionService.RunResult run = sandbox.run(
                attempt,
                program,
                input,
                problem.getTimeLimitMs(),
                problem.getMemoryLimitMb()
        );
        String location = displayLocation == null || displayLocation.isBlank()
                ? executionName : displayLocation;
        if (!run.trustedMetrics()) {
            throw new BusinessException(503, "Sandbox result was unavailable while checking " + location);
        }
        if (run.timedOut()) {
            throw new BusinessException(422, "Solution exceeded the time limit on " + location);
        }
        if (run.memoryExceeded()) {
            throw new BusinessException(422, "Solution exceeded the memory limit on " + location);
        }
        if (run.outputExceeded()) {
            throw new BusinessException(422, "Solution exceeded the output limit on " + location);
        }
        if (run.exitCode() != 0) {
            throw new BusinessException(422, "Solution failed to run on " + location);
        }
        if (compareExpectedOutput && !comparator.matches(run.stdout(), expectedOutput)) {
            throw new BusinessException(422, "Solution output does not match " + location);
        }
        return run.stdout();
    }

    private ProblemSolutionVO activateVerifiedSolution(
            ProblemEntity verifiedProblem,
            SaveProblemSolutionDTO request,
            String verifiedSnapshot,
            boolean generateExpectedOutputs,
            Map<Long, String> generatedOutputs,
            com.example.problem.domain.change.ProblemEvaluationChanges.Request intent
    ) {
        if (problemMapper.lockById(verifiedProblem.getId()) == null) {
            throw new BusinessException(404, "Problem not found: " + verifiedProblem.getProblemKey());
        }
        var replay=changes.replay(verifiedProblem.getId(),intent,ProblemSolutionVO.class);
        if (replay!=null) return replay;
        contestVisibilityService.requireEvaluationWritable(verifiedProblem.getId());
        ProblemEntity currentProblem = problemService.getProblemEntity(verifiedProblem.getProblemKey());
        List<TestCaseEntity> currentCases = problemService.listTestCases(verifiedProblem.getId());
        if (!verifiedSnapshot.equals(verificationFingerprint(currentProblem, currentCases))) {
            throw new BusinessException(409, "Problem or judge cases changed during solution verification; retry");
        }
        boolean currentlyHasActiveSolution = problemService.hasActiveReferenceSolution(currentProblem.getId());
        if (generateExpectedOutputs == currentlyHasActiveSolution) {
            throw new BusinessException(409, "Reference solution state changed during verification; retry");
        }

        int version = solutionMapper.selectList(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                        .eq(ProblemSolutionEntity::getProblemId, currentProblem.getId())
                        .eq(ProblemSolutionEntity::getLanguage, request.getLanguage().name())
                        .orderByDesc(ProblemSolutionEntity::getVersion))
                .stream()
                .map(ProblemSolutionEntity::getVersion)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(0) + 1;
        LocalDateTime now = LocalDateTime.now();
        ProblemSolutionEntity entity = new ProblemSolutionEntity();
        entity.setProblemId(currentProblem.getId());
        entity.setLanguage(request.getLanguage().name());
        entity.setSourceCode(request.getSourceCode());
        entity.setVersion(version);
        entity.setActive(false);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        solutionMapper.insert(entity);

        if (generateExpectedOutputs) {
            for (TestCaseEntity testCase : currentCases) {
                if (Boolean.TRUE.equals(testCase.getSample())) continue;
                String generated = generatedOutputs.get(testCase.getId());
                if (generated == null) {
                    throw new BusinessException(409, "Judge cases changed during solution verification; retry");
                }
                testCase.setExpectedOutput(generated);
            }
        }
        var activeIds=new java.util.ArrayList<>(solutionMapper.selectList(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                .eq(ProblemSolutionEntity::getProblemId,currentProblem.getId()).eq(ProblemSolutionEntity::getActive,true)
                .ne(ProblemSolutionEntity::getLanguage,request.getLanguage().name())).stream().map(ProblemSolutionEntity::getId).toList());
        activeIds.add(entity.getId());
        var operation=changes.stagePlan(currentProblem,"ACTIVATE_SOLUTION",
                new com.example.problem.domain.change.EvaluationChangePlan(currentCases,activeIds,List.of()),intent);
        entity.setActive(operation.effective());
        var view=toVO(entity);
        view.setOperation(operation);
        return changes.remember(intent,view);
    }

    private String verificationFingerprint(ProblemEntity problem, List<TestCaseEntity> cases) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            add(digest, problem.getId());
            add(digest, problem.getProblemKey());
            add(digest, problem.getSampleInput());
            add(digest, problem.getSampleOutput());
            add(digest, problem.getTimeLimitMs());
            add(digest, problem.getMemoryLimitMb());
            for (TestCaseEntity testCase : cases) {
                add(digest, testCase.getId());
                add(digest, testCase.getCaseIndex());
                add(digest, Boolean.TRUE.equals(testCase.getSample()));
                add(digest, testCase.getInputData());
                add(digest, testCase.getExpectedOutput());
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private void ensureLegacySampleMirror(ProblemEntity problem, List<TestCaseEntity> samples) {
        TestCaseEntity first = samples.getFirst();
        String problemInput = problem.getSampleInput() == null ? "" : problem.getSampleInput();
        String problemOutput = problem.getSampleOutput() == null ? "" : problem.getSampleOutput();
        boolean inputMatches = TestCaseInputNormalizer.canonicalizeForDuplicateCheck(first.getInputData())
                .equals(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(problemInput));
        boolean outputMatches = comparator.matches(first.getExpectedOutput(), problemOutput);
        if (!inputMatches || !outputMatches) {
            throw new BusinessException(409,
                    "Problem sample metadata is inconsistent with sample test case");
        }
    }

    private void add(MessageDigest digest, Object value) {
        byte[] bytes = String.valueOf(value).getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private ProblemSolutionVO toVO(ProblemSolutionEntity entity) {
        ProblemSolutionVO vo = new ProblemSolutionVO();
        vo.setId(entity.getId());
        vo.setLanguage(Language.valueOf(entity.getLanguage()));
        vo.setSourceCode(entity.getSourceCode());
        vo.setVersion(entity.getVersion());
        vo.setActive(entity.getActive());
        vo.setCreatedAt(entity.getCreatedAt());
        vo.setUpdatedAt(entity.getUpdatedAt());
        return vo;
    }
    private record VerificationResult(Map<Long, String> generatedOutputs) {
    }

}
