package com.example.problem.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.aigen.InputSpec;
import com.example.common.aigen.InputSpecValidator;
import com.example.common.exception.BusinessException;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.CreateAiTestGenerationDTO;
import com.example.pojo.dto.PromoteAiTestInputDTO;
import com.example.pojo.dto.SaveAiTestInputDraftDTO;
import com.example.pojo.entity.AiGenerationCallEntity;
import com.example.pojo.entity.AiTestGenerationEntity;
import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.AiCandidateValidationStatus;
import com.example.pojo.enums.AiGenerationStatus;
import com.example.pojo.vo.AiTestGenerationVO;
import com.example.pojo.vo.AiTestInputCandidateVO;
import com.example.pojo.vo.CreateAiTestGenerationVO;
import com.example.pojo.vo.KnowledgeRetrievalVO;
import com.example.pojo.vo.PromoteAiTestInputVO;
import com.example.pojo.vo.SaveAiTestInputDraftVO;
import com.example.problem.ai.AiTestCaseAgentClient;
import com.example.problem.mapper.AiGenerationCallMapper;
import com.example.problem.mapper.AiTestGenerationMapper;
import com.example.problem.mapper.AiTestInputCandidateMapper;
import com.example.problem.service.AiTestGenerationService;
import com.example.problem.service.DiscriminationScoringService;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ReferenceSolutionService;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

@Service
public class AiTestGenerationServiceImpl implements AiTestGenerationService {
    private static final Logger log = LoggerFactory.getLogger(AiTestGenerationServiceImpl.class);
    private static final Set<String> ALLOWED_STRATEGIES = Set.of("BALANCED", "BOUNDARY", "RANDOM", "CUSTOM");
    private static final Set<String> ALLOWED_CATEGORIES = Set.of(
            "NORMAL", "BOUNDARY", "MINIMUM", "MAXIMUM", "ADVERSARIAL", "NO_SOLUTION", "RANDOM"
    );
    private static final Set<String> ACTIVE_STATUSES = Set.of(
            AiGenerationStatus.QUEUED.name(),
            AiGenerationStatus.GENERATING.name(),
            AiGenerationStatus.VALIDATING.name(),
            AiGenerationStatus.EXECUTING.name()
    );

    private final AiTestGenerationMapper generationMapper;
    private final AiTestInputCandidateMapper candidateMapper;
    private final AiGenerationCallMapper callMapper;
    private final ProblemService problemService;
    private final CurrentUserAccess userService;
    private final AiTestCaseAgentClient agentClient;
    private final AiGenerationProperties properties;
    private final ReferenceSolutionService referenceSolutionService;
    private final DiscriminationScoringService discriminationScoringService;
    private final ObjectMapper objectMapper;
    private final ExecutorService executor;
    private final com.example.problem.domain.change.ProblemEvaluationChanges changes;

    public AiTestGenerationServiceImpl(
            AiTestGenerationMapper generationMapper,
            AiTestInputCandidateMapper candidateMapper,
            AiGenerationCallMapper callMapper,
            ProblemService problemService,
            CurrentUserAccess userService,
            AiTestCaseAgentClient agentClient,
            AiGenerationProperties properties,
            ReferenceSolutionService referenceSolutionService,
            DiscriminationScoringService discriminationScoringService,
            ObjectMapper objectMapper,
            @Qualifier("aiGenerationExecutor") ExecutorService executor,
            com.example.problem.domain.change.ProblemEvaluationChanges changes
    ) {
        this.generationMapper = generationMapper;
        this.candidateMapper = candidateMapper;
        this.callMapper = callMapper;
        this.problemService = problemService;
        this.userService = userService;
        this.agentClient = agentClient;
        this.properties = properties;
        this.referenceSolutionService = referenceSolutionService;
        this.discriminationScoringService = discriminationScoringService;
        this.objectMapper = objectMapper;
        this.executor = executor;
        this.changes=changes;
    }

    @PostConstruct
    void recoverInterruptedTasks() {
        try {
            List<AiTestGenerationEntity> interrupted = generationMapper.selectList(
                    Wrappers.<AiTestGenerationEntity>lambdaQuery()
                            .in(AiTestGenerationEntity::getStatus,
                                    AiGenerationStatus.GENERATING.name(),
                                    AiGenerationStatus.VALIDATING.name(),
                                    AiGenerationStatus.EXECUTING.name())
            );
            for (AiTestGenerationEntity generation : interrupted) {
                failGeneration(generation, "Generation interrupted by a previous server shutdown");
            }
            List<AiTestGenerationEntity> queued = generationMapper.selectList(
                    Wrappers.<AiTestGenerationEntity>lambdaQuery()
                            .eq(AiTestGenerationEntity::getStatus, AiGenerationStatus.QUEUED.name())
                            .orderByAsc(AiTestGenerationEntity::getCreatedAt)
            );
            for (AiTestGenerationEntity generation : queued) {
                try {
                    enqueue(generation.getId(), taskRequest(generation));
                } catch (RejectedExecutionException ex) {
                    failGeneration(generation, "AI generation queue was full after server restart");
                }
            }
        } catch (Exception ex) {
            log.warn("Unable to recover interrupted AI generation tasks during startup", ex);
        }
    }

    @Override
    public synchronized CreateAiTestGenerationVO create(
            String problemKey,
            CreateAiTestGenerationDTO request,
            String idempotencyKey
    ) {
        normalizeAndValidate(request);
        ProblemEntity problem = problemService.getProblemEntity(problemKey);
        Long userId = userService.requireCurrentUser().userId();
        String normalizedIdempotencyKey = normalizeIdempotencyKey(idempotencyKey);
        String requestHash = requestHash(problem, request);

        if (normalizedIdempotencyKey != null) {
            AiTestGenerationEntity existing = generationMapper.selectOne(Wrappers.<AiTestGenerationEntity>lambdaQuery()
                    .eq(AiTestGenerationEntity::getUserId, userId)
                    .eq(AiTestGenerationEntity::getIdempotencyKey, normalizedIdempotencyKey));
            if (existing != null) {
                if (!requestHash.equals(existing.getRequestHash())) {
                    throw new BusinessException(409, "Idempotency-Key was already used with different parameters");
                }
                return toCreateResponse(existing);
            }
        }

        Long activeForProblem = generationMapper.selectCount(Wrappers.<AiTestGenerationEntity>lambdaQuery()
                .eq(AiTestGenerationEntity::getUserId, userId)
                .eq(AiTestGenerationEntity::getProblemId, problem.getId())
                .in(AiTestGenerationEntity::getStatus, ACTIVE_STATUSES));
        if (activeForProblem > 0) {
            throw new BusinessException(409, "An AI input generation task is already running for this problem");
        }
        Long activeForUser = generationMapper.selectCount(Wrappers.<AiTestGenerationEntity>lambdaQuery()
                .eq(AiTestGenerationEntity::getUserId, userId)
                .in(AiTestGenerationEntity::getStatus, ACTIVE_STATUSES));
        if (activeForUser >= Math.max(1, properties.getMaxPendingJobsPerUser())) {
            throw new BusinessException(429, "Too many pending AI generation tasks");
        }

        AiTestGenerationEntity generation = new AiTestGenerationEntity();
        generation.setId("tcg_" + compactUuid());
        generation.setProblemId(problem.getId());
        generation.setProblemKey(problem.getProblemKey());
        generation.setUserId(userId);
        generation.setStatus(AiGenerationStatus.QUEUED.name());
        generation.setStage("QUEUED");
        generation.setRequestedCount(request.getCaseCount());
        generation.setGeneratedCount(0);
        generation.setValidCount(0);
        generation.setStrategy(request.getStrategy());
        generation.setCategories(toJson(request.getCategories()));
        generation.setAvoidExistingCases(request.getAvoidExistingCases());
        generation.setSeedValue(request.getSeed());
        generation.setAdditionalRequirements(request.getAdditionalRequirements());
        generation.setIdempotencyKey(normalizedIdempotencyKey);
        generation.setRequestHash(requestHash);
        generation.setProblemVersionHash(problemVersionHash(problem));
        generation.setWarnings("[]");
        generation.setCreatedAt(LocalDateTime.now());
        generationMapper.insert(generation);

        CreateAiTestGenerationDTO taskRequest = copyRequest(request);
        try {
            enqueue(generation.getId(), taskRequest);
        } catch (RejectedExecutionException ex) {
            failGeneration(generation, "AI generation queue is full");
            throw new BusinessException(503, "AI generation queue is full; try again later");
        }
        return toCreateResponse(generation);
    }

    private void enqueue(String generationId, CreateAiTestGenerationDTO request) {
        executor.execute(() -> execute(generationId, request));
    }

    private void failGeneration(AiTestGenerationEntity generation, String message) {
        generation.setStatus(AiGenerationStatus.FAILED.name());
        generation.setStage("FAILED");
        generation.setErrorMessage(message);
        generation.setFinishedAt(LocalDateTime.now());
        generationMapper.updateById(generation);
    }

    private CreateAiTestGenerationDTO taskRequest(AiTestGenerationEntity generation) {
        CreateAiTestGenerationDTO request = new CreateAiTestGenerationDTO();
        request.setCaseCount(generation.getRequestedCount());
        request.setStrategy(generation.getStrategy());
        request.setCategories(fromJsonList(generation.getCategories()));
        request.setAvoidExistingCases(generation.getAvoidExistingCases());
        request.setSeed(generation.getSeedValue());
        request.setAdditionalRequirements(generation.getAdditionalRequirements());
        return request;
    }

    @Override
    public AiTestGenerationVO get(String generationId) {
        AiTestGenerationEntity generation = requireGeneration(generationId);
        Long userId = userService.requireCurrentUser().userId();
        if (!generation.getUserId().equals(userId)) {
            throw new BusinessException(403, "Generation task does not belong to current user");
        }
        return toResponse(generation);
    }

    @Override
    public SaveAiTestInputDraftVO saveDraft(String generationId, SaveAiTestInputDraftDTO request) {
        AiTestGenerationEntity generation = requireGeneration(generationId);
        requireOwner(generation);
        if (!isTerminalSuccess(generation)) {
            throw new BusinessException(409, "Generation task is not ready for saving");
        }
        ProblemEntity currentProblem = currentProblem(generation);
        requireUnchanged(generation, currentProblem);
        List<AiTestInputCandidateEntity> candidates = findCandidates(generationId, request, false);
        LocalDateTime savedAt = LocalDateTime.now();
        for (AiTestInputCandidateEntity candidate : candidates) {
            if (!AiCandidateValidationStatus.READY.name().equals(candidate.getValidationStatus())) {
                throw new BusinessException(422, "Only READY candidates can be saved");
            }
            candidate.setSaved(true);
            candidate.setSavedAt(savedAt);
            candidateMapper.updateById(candidate);
        }
        return new SaveAiTestInputDraftVO(
                candidates.size(),
                candidates.stream().map(AiTestInputCandidateEntity::getId).toList()
        );
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @Override
    public PromoteAiTestInputVO promote(String generationId, PromoteAiTestInputDTO request) {
        AiTestGenerationEntity generation = requireGeneration(generationId);
        requireOwner(generation);
        if (request == null || !Boolean.TRUE.equals(request.getConfirmReviewed())) {
            throw new BusinessException(422, "Teacher review confirmation is required");
        }
        if (!isTerminalSuccess(generation)) {
            throw new BusinessException(409, "Generation task is not ready for promotion");
        }
        ProblemEntity problem = currentProblem(generation);
        List<String> candidateIds = requestedCandidateIds(request);
        var intent=changes.request(problem.getId(),"PROMOTE_AI",request.getOperationId(),List.of(generationId,candidateIds));
        var replay=changes.replay(problem.getId(),intent,PromoteAiTestInputVO.class);
        if (replay!=null) {
            replay.setPromotedCount(replay.getOperation().effective() ? replay.getCaseIndexes().size() : 0);
            return replay;
        }
        problem=problemService.lockProblemForUpdate(problem.getProblemKey());
        requireUnchanged(generation,problem);
        List<AiTestInputCandidateEntity> candidates = candidateMapper.selectList(
                Wrappers.<AiTestInputCandidateEntity>lambdaQuery()
                        .eq(AiTestInputCandidateEntity::getGenerationId, generationId)
                        .in(AiTestInputCandidateEntity::getId, candidateIds)
                        .eq(AiTestInputCandidateEntity::getValidationStatus, AiCandidateValidationStatus.READY.name())
                        .eq(AiTestInputCandidateEntity::getPromoted, false)
        );
        if (candidates.size() != candidateIds.size()) {
            throw new BusinessException(422, "One or more candidates are invalid or already promoted");
        }
        candidates.sort(Comparator.comparingInt(candidate -> candidateIds.indexOf(candidate.getId())));
        Long reviewerId = userService.requireCurrentUser().userId();
        LocalDateTime reviewedAt = LocalDateTime.now();
        for (AiTestInputCandidateEntity candidate : candidates) {
            candidate.setReviewedBy(reviewerId);
            candidate.setReviewedAt(reviewedAt);
            candidateMapper.updateById(candidate);
        }
        return referenceSolutionService.promote(generationId,problem,candidates,intent.id());
    }

    void execute(String generationId, CreateAiTestGenerationDTO request) {
        AiTestGenerationEntity generation = null;
        try {
            generation = requireGeneration(generationId);
            ProblemEntity problem = problemService.getProblemEntity(generation.getProblemKey());
            requireUnchanged(generation, problem);
            generation.setStartedAt(LocalDateTime.now());

            moveStage(generation, AiGenerationStatus.GENERATING, "SPEC");
            InputSpec inputSpec = resolveInputSpec(generation, problem);
            ExistingInputs existingInputs = existingInputs(
                    problem,
                    Boolean.TRUE.equals(request.getAvoidExistingCases())
            );

            moveStage(generation, AiGenerationStatus.GENERATING, "GENERATE");
            GeneratedBatch generatedBatch =
                    generateWorkflow(generation, problem, request, inputSpec, existingInputs.summary());
            List<AiTestCaseAgentClient.GeneratedCandidate> generated = generatedBatch.candidates();
            generation.setGeneratedCount(generated.size());

            moveStage(generation, AiGenerationStatus.VALIDATING, "VALIDATE");
            List<AiTestInputCandidateEntity> candidates = buildCandidates(
                    generationId,
                    generated,
                    inputSpec,
                    existingInputs.canonicalInputs(),
                    isNoStdinProblem(problem, inputSpec)
            );
            candidates.forEach(candidateMapper::insert);

            List<AiTestInputCandidateEntity> structurallyValid = candidates.stream()
                    .filter(candidate -> AiCandidateValidationStatus.INPUT_VALID.name().equals(candidate.getValidationStatus()))
                    .toList();
            moveStage(generation, AiGenerationStatus.EXECUTING, "EXECUTE");
            List<ReferenceSolutionService.ExpectedOutput> expectedOutputs =
                    structurallyValid.isEmpty()
                            ? List.of()
                            : referenceSolutionService.deriveExpectedOutputs(problem, structurallyValid);
            applyExpectedOutputs(candidates, expectedOutputs);

            List<String> warnings = new ArrayList<>();
            List<AiTestInputCandidateEntity> readyCandidates = candidates.stream()
                    .filter(candidate -> AiCandidateValidationStatus.READY.name().equals(candidate.getValidationStatus()))
                    .toList();
            if (properties.isScoringEnabled() && !readyCandidates.isEmpty()) {
                moveStage(generation, AiGenerationStatus.EXECUTING, "SCORE");
                try {
                    discriminationScoringService.score(problem, readyCandidates);
                } catch (Exception ex) {
                    log.warn("Discrimination scoring failed for generation {}", generation.getId(), ex);
                    warnings.add("Discrimination scoring was unavailable");
                }
            }
            if (generated.size() < request.getCaseCount()) {
                warnings.add("LLM returned fewer inputs than requested");
            }
            if (generatedBatch.partial()) {
                warnings.add("Python workflow returned reviewer-approved partial results");
            }
            long readyCount = candidates.stream()
                    .filter(candidate -> AiCandidateValidationStatus.READY.name().equals(candidate.getValidationStatus()))
                    .count();
            generation.setValidCount((int) readyCount);
            generation.setWarnings(toJson(warnings));
            generation.setFinishedAt(LocalDateTime.now());
            if (readyCount == 0) {
                generation.setStatus(AiGenerationStatus.FAILED.name());
                generation.setStage("FAILED");
                generation.setErrorMessage("No candidate passed validation and reference solution execution");
            } else if (readyCount == request.getCaseCount()
                    && generated.size() == request.getCaseCount()
                    && !generatedBatch.partial()) {
                generation.setStatus(AiGenerationStatus.SUCCEEDED.name());
                generation.setStage("COMPLETE");
            } else {
                generation.setStatus(AiGenerationStatus.PARTIAL_SUCCESS.name());
                generation.setStage("COMPLETE");
            }
            generationMapper.updateById(generation);
        } catch (Exception ex) {
            if (generation != null) {
                generation.setStatus(AiGenerationStatus.FAILED.name());
                generation.setStage("FAILED");
                generation.setErrorMessage(safeMessage(ex));
                generation.setFinishedAt(LocalDateTime.now());
                generationMapper.updateById(generation);
            } else {
                log.error("AI generation {} failed before its row could be loaded", generationId, ex);
            }
        }
    }

    private InputSpec resolveInputSpec(AiTestGenerationEntity generation, ProblemEntity problem) {
        if (generation.getInputSpec() != null && !generation.getInputSpec().isBlank()) {
            return fromJson(generation.getInputSpec(), InputSpec.class);
        }
        AiTestGenerationEntity cached = generationMapper.selectOne(
                Wrappers.<AiTestGenerationEntity>lambdaQuery()
                        .eq(AiTestGenerationEntity::getProblemId, problem.getId())
                        .eq(AiTestGenerationEntity::getProblemVersionHash, generation.getProblemVersionHash())
                        .isNotNull(AiTestGenerationEntity::getInputSpec)
                        .orderByDesc(AiTestGenerationEntity::getCreatedAt)
                        .last("limit 1")
        );
        InputSpec spec;
        if (cached != null && cached.getInputSpec() != null && !cached.getInputSpec().isBlank()) {
            spec = fromJson(cached.getInputSpec(), InputSpec.class);
        } else {
            AiTestCaseAgentClient.AgentCall<InputSpec> call = agentClient.extractInputSpec(problem);
            recordCall(generation.getId(), "SPEC", call);
            spec = call.value();
        }
        generation.setInputSpec(toJson(spec));
        generationMapper.updateById(generation);
        return spec;
    }

    private GeneratedBatch generateWorkflow(
            AiTestGenerationEntity generation,
            ProblemEntity problem,
            CreateAiTestGenerationDTO request,
            InputSpec inputSpec,
            AiTestCaseAgentClient.ExistingSummary existingSummary
    ) {
        AiTestCaseAgentClient.AgentCall<List<AiTestCaseAgentClient.GeneratedCandidate>> call =
                agentClient.generateCall(problem, request, inputSpec, existingSummary);
        recordCall(generation.getId(), "GENERATE", call);
        return new GeneratedBatch(call.value(), "PARTIAL".equals(call.workflowStatus()));
    }

    private List<AiTestInputCandidateEntity> buildCandidates(
            String generationId,
            List<AiTestCaseAgentClient.GeneratedCandidate> generated,
            InputSpec inputSpec,
            Set<String> seenInputs,
            boolean noStdinProblem
    ) {
        List<AiTestInputCandidateEntity> candidates = new ArrayList<>();
        int index = 1;
        for (AiTestCaseAgentClient.GeneratedCandidate item : generated) {
            AiTestInputCandidateEntity candidate = newCandidate(generationId, index++, item);
            String input = normalizeInput(item.inputData());
            String canonicalInput = TestCaseInputNormalizer.canonicalizeForDuplicateCheck(input);
            candidate.setInputData(input);
            List<String> l1Violations = new ArrayList<>();
            if (!isValidUtf8(input)) {
                l1Violations.add("inputData is not valid UTF-8");
                candidate.setValidationStatus(AiCandidateValidationStatus.INVALID_FORMAT.name());
            } else if (input.getBytes(StandardCharsets.UTF_8).length > properties.getMaxInputBytes()) {
                l1Violations.add("inputData exceeds the configured byte limit");
                candidate.setValidationStatus(AiCandidateValidationStatus.LIMIT_EXCEEDED.name());
            } else if (!seenInputs.add(canonicalInput)) {
                l1Violations.add("inputData duplicates an existing or generated input");
                candidate.setValidationStatus(AiCandidateValidationStatus.DUPLICATE.name());
            } else {
                candidate.setValidationStatus(AiCandidateValidationStatus.INPUT_VALID.name());
            }

            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("l1", Map.of("passed", l1Violations.isEmpty(), "violations", l1Violations));
            if (AiCandidateValidationStatus.INPUT_VALID.name().equals(candidate.getValidationStatus())) {
                List<InputSpecValidator.Violation> l2 = validateInputSpec(input, inputSpec, noStdinProblem);
                detail.put("l2", Map.of(
                        "passed", l2.isEmpty(),
                        "violations", l2.stream().map(this::violationText).toList()
                ));
                if (!l2.isEmpty()) {
                    candidate.setValidationStatus(AiCandidateValidationStatus.SPEC_VIOLATION.name());
                    candidate.setWarnings(toJson(l2.stream().map(this::violationText).toList()));
                }
            }
            candidate.setValidationDetail(toJson(detail));
            candidates.add(candidate);
        }
        return candidates;
    }

    private void applyExpectedOutputs(
            List<AiTestInputCandidateEntity> candidates,
            List<ReferenceSolutionService.ExpectedOutput> outputs
    ) {
        Map<String, ReferenceSolutionService.ExpectedOutput> byId = outputs.stream()
                .collect(java.util.stream.Collectors.toMap(
                        ReferenceSolutionService.ExpectedOutput::candidateId,
                        item -> item,
                        (left, right) -> right
                ));
        for (AiTestInputCandidateEntity candidate : candidates) {
            ReferenceSolutionService.ExpectedOutput output = byId.get(candidate.getId());
            if (output == null) {
                continue;
            }
            candidate.setExpectedOutput(output.expectedOutput());
            candidate.setValidationStatus(output.validationStatus());
            candidate.setSolutionAgreement(output.solutionAgreement());
            candidate.setOracleFingerprint(output.oracleFingerprint());
            Map<String, Object> detail = readObject(candidate.getValidationDetail());
            detail.put("execute", Map.of(
                    "passed", AiCandidateValidationStatus.READY.name().equals(output.validationStatus()),
                    "status", output.validationStatus(),
                    "agreement", output.solutionAgreement() == null ? "" : output.solutionAgreement(),
                    "reason", output.detail() == null ? "" : output.detail()
            ));
            candidate.setValidationDetail(toJson(detail));
            if (!AiCandidateValidationStatus.READY.name().equals(output.validationStatus())
                    && output.detail() != null) {
                candidate.setWarnings(toJson(List.of(output.detail())));
            }
            candidateMapper.updateById(candidate);
        }
    }

    private AiTestInputCandidateEntity newCandidate(
            String generationId,
            int index,
            AiTestCaseAgentClient.GeneratedCandidate item
    ) {
        AiTestInputCandidateEntity candidate = new AiTestInputCandidateEntity();
        candidate.setId("case_" + compactUuid());
        candidate.setGenerationId(generationId);
        candidate.setCandidateIndex(index);
        candidate.setCategory(item.category());
        candidate.setExplanation(item.explanation());
        candidate.setCoveredRisks(toJson(item.coveredRisks()));
        candidate.setSaved(false);
        candidate.setPromoted(false);
        candidate.setCreatedAt(LocalDateTime.now());
        candidate.setWarnings("[]");
        return candidate;
    }

    private ExistingInputs existingInputs(ProblemEntity problem, boolean avoidExistingCases) {
        Set<String> inputs = new LinkedHashSet<>();
        if (!isEmptySample(problem.getSampleInput())) {
            inputs.add(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(problem.getSampleInput()));
        }
        if (avoidExistingCases) {
            for (TestCaseEntity testCase : problemService.listTestCases(problem.getId())) {
                inputs.add(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(testCase.getInputData()));
            }
        }
        List<String> hashes = inputs.stream().map(this::sha256).toList();
        AiTestCaseAgentClient.ExistingSummary summary = new AiTestCaseAgentClient.ExistingSummary(
                inputs.size(),
                hashes,
                Map.of()
        );
        return new ExistingInputs(inputs, summary);
    }

    private List<InputSpecValidator.Violation> validateInputSpec(
            String input,
            InputSpec inputSpec,
            boolean noStdinProblem
    ) {
        if (!noStdinProblem) {
            return InputSpecValidator.validate(input, inputSpec);
        }
        if (input.isEmpty()) {
            return List.of();
        }
        return List.of(new InputSpecValidator.Violation(
                "NO_STDIN",
                "$",
                "Problem does not accept standard input"
        ));
    }

    private boolean isNoStdinProblem(ProblemEntity problem, InputSpec inputSpec) {
        return inputSpec != null && inputSpec.lines().isEmpty() && isEmptySample(problem.getSampleInput());
    }

    private boolean isEmptySample(String value) {
        return TestCaseInputNormalizer.normalizeLineEndings(value).stripTrailing().isEmpty();
    }

    private void recordCall(String generationId, String stage, AiTestCaseAgentClient.AgentCall<?> call) {
        AiGenerationCallEntity entity = new AiGenerationCallEntity();
        entity.setGenerationId(generationId);
        entity.setStage(stage);
        entity.setPrompt(trimAudit(call.prompt()));
        entity.setRawResponse(trimAudit(call.rawResponse()));
        entity.setPromptTokens(call.promptTokens());
        entity.setCompletionTokens(call.completionTokens());
        entity.setDurationMs(call.durationMs());
        entity.setCreatedAt(LocalDateTime.now());
        callMapper.insert(entity);
    }

    private void moveStage(
            AiTestGenerationEntity generation,
            AiGenerationStatus status,
            String stage
    ) {
        generation.setStatus(status.name());
        generation.setStage(stage);
        generationMapper.updateById(generation);
    }

    private void normalizeAndValidate(CreateAiTestGenerationDTO request) {
        if (request == null) {
            throw new BusinessException(400, "request body is required");
        }
        if (request.getCaseCount() == null || request.getCaseCount() < 1
                || request.getCaseCount() > properties.getMaxCaseCount()) {
            throw new BusinessException(400, "caseCount must be between 1 and " + properties.getMaxCaseCount());
        }
        String strategy = request.getStrategy() == null
                ? "BALANCED"
                : request.getStrategy().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_STRATEGIES.contains(strategy)) {
            throw new BusinessException(400, "strategy is invalid");
        }
        request.setStrategy(strategy);
        List<String> categories;
        if (request.getCategories() == null || request.getCategories().isEmpty()) {
            categories = defaultCategories(strategy);
        } else {
            if (request.getCategories().stream().anyMatch(item -> item == null || item.isBlank())) {
                throw new BusinessException(400, "categories must not contain null or blank values");
            }
            categories = request.getCategories().stream()
                    .map(item -> item.trim().toUpperCase(Locale.ROOT))
                    .distinct()
                    .toList();
        }
        if (!ALLOWED_CATEGORIES.containsAll(categories)) {
            throw new BusinessException(400, "categories contains an invalid value");
        }
        request.setCategories(categories);
        request.setAvoidExistingCases(request.getAvoidExistingCases() == null || request.getAvoidExistingCases());
        String requirements = request.getAdditionalRequirements();
        if (requirements != null) {
            requirements = requirements.trim();
            if (requirements.length() > properties.getMaxAdditionalRequirementsLength()) {
                throw new BusinessException(400, "additionalRequirements is too long");
            }
            request.setAdditionalRequirements(requirements.isEmpty() ? null : requirements);
        }
    }

    private List<String> defaultCategories(String strategy) {
        return switch (strategy) {
            case "BOUNDARY" -> List.of("BOUNDARY", "MINIMUM", "MAXIMUM");
            case "RANDOM" -> List.of("RANDOM", "NORMAL");
            default -> List.of("NORMAL", "BOUNDARY", "MINIMUM", "MAXIMUM", "ADVERSARIAL");
        };
    }

    private AiTestGenerationEntity requireGeneration(String generationId) {
        AiTestGenerationEntity generation = generationMapper.selectById(generationId);
        if (generation == null) {
            throw new BusinessException(404, "AI input generation task not found: " + generationId);
        }
        return generation;
    }

    private void requireOwner(AiTestGenerationEntity generation) {
        Long userId = userService.requireCurrentUser().userId();
        if (!generation.getUserId().equals(userId)) {
            throw new BusinessException(403, "Generation task does not belong to current user");
        }
    }

    private ProblemEntity currentProblem(AiTestGenerationEntity generation) {
        return problemService.getProblemEntity(generation.getProblemKey());
    }

    private void requireUnchanged(AiTestGenerationEntity generation, ProblemEntity problem) {
        if (!generation.getProblemVersionHash().equals(problemVersionHash(problem))) {
            throw new BusinessException(409, "Problem content changed after this generation task was created");
        }
    }

    private boolean isTerminalSuccess(AiTestGenerationEntity generation) {
        return Set.of(AiGenerationStatus.SUCCEEDED.name(), AiGenerationStatus.PARTIAL_SUCCESS.name())
                .contains(generation.getStatus());
    }

    private List<AiTestInputCandidateEntity> findCandidates(
            String generationId,
            SaveAiTestInputDraftDTO request,
            boolean requireReady
    ) {
        List<String> candidateIds = request == null || request.getCandidateIds() == null
                ? List.of()
                : request.getCandidateIds().stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (candidateIds.isEmpty()) {
            throw new BusinessException(400, "candidateIds is required");
        }
        var query = Wrappers.<AiTestInputCandidateEntity>lambdaQuery()
                .eq(AiTestInputCandidateEntity::getGenerationId, generationId)
                .in(AiTestInputCandidateEntity::getId, candidateIds);
        if (requireReady) {
            query.eq(AiTestInputCandidateEntity::getValidationStatus, AiCandidateValidationStatus.READY.name());
        }
        List<AiTestInputCandidateEntity> candidates = candidateMapper.selectList(query);
        if (candidates.size() != candidateIds.size()) {
            throw new BusinessException(404, "One or more candidates were not found");
        }
        candidates.sort(Comparator.comparingInt(candidate -> candidateIds.indexOf(candidate.getId())));
        return candidates;
    }

    private List<String> requestedCandidateIds(PromoteAiTestInputDTO request) {
        if (request == null || request.getCandidateIds() == null) {
            throw new BusinessException(400, "candidateIds is required");
        }
        List<String> ids = request.getCandidateIds().stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            throw new BusinessException(400, "candidateIds is required");
        }
        return ids;
    }

    private AiTestGenerationVO toResponse(AiTestGenerationEntity generation) {
        AiTestGenerationVO response = new AiTestGenerationVO();
        response.setGenerationId(generation.getId());
        response.setProblemId(generation.getProblemKey());
        response.setStatus(AiGenerationStatus.valueOf(generation.getStatus()));
        response.setStage(generation.getStage());
        response.setInputSpec(generation.getInputSpec());
        response.setRequestedCount(generation.getRequestedCount());
        response.setGeneratedCount(generation.getGeneratedCount());
        response.setValidCount(generation.getValidCount());
        response.setWarnings(fromJsonList(generation.getWarnings()));
        response.setErrorMessage(generation.getErrorMessage());
        response.setCreatedAt(generation.getCreatedAt());
        response.setFinishedAt(generation.getFinishedAt());
        if (generation.getGeneratedCount() != null && generation.getGeneratedCount() > 0) {
            response.setKnowledgeRetrieval(readKnowledgeRetrieval(generation.getId()));
        }
        response.setCandidates(candidateMapper.selectList(Wrappers.<AiTestInputCandidateEntity>lambdaQuery()
                        .eq(AiTestInputCandidateEntity::getGenerationId, generation.getId())
                        .orderByAsc(AiTestInputCandidateEntity::getCandidateIndex))
                .stream().map(this::toCandidateVO).toList());
        return response;
    }

    private KnowledgeRetrievalVO readKnowledgeRetrieval(String generationId) {
        AiGenerationCallEntity call = callMapper.selectOne(Wrappers.<AiGenerationCallEntity>lambdaQuery()
                .select(AiGenerationCallEntity::getRawResponse)
                .eq(AiGenerationCallEntity::getGenerationId, generationId)
                .eq(AiGenerationCallEntity::getStage, "GENERATE")
                .orderByDesc(AiGenerationCallEntity::getId)
                .last("limit 1"));
        if (call == null || call.getRawResponse() == null || call.getRawResponse().isBlank()) {
            return null;
        }
        try {
            var audit = objectMapper.readTree(call.getRawResponse());
            var retrieval = audit == null ? null : audit.get("retrieval");
            return retrieval == null || retrieval.isNull() ? null
                    : objectMapper.treeToValue(retrieval, KnowledgeRetrievalVO.class);
        } catch (JacksonException ex) {
            log.debug("Knowledge retrieval audit is unavailable for generation {}", generationId);
            return null;
        }
    }

    private AiTestInputCandidateVO toCandidateVO(AiTestInputCandidateEntity candidate) {
        AiTestInputCandidateVO vo = new AiTestInputCandidateVO();
        vo.setCandidateId(candidate.getId());
        vo.setCategory(candidate.getCategory());
        vo.setInputData(candidate.getInputData());
        vo.setExpectedOutput(candidate.getExpectedOutput());
        vo.setExplanation(candidate.getExplanation());
        vo.setCoveredRisks(fromJsonList(candidate.getCoveredRisks()));
        vo.setValidationStatus(AiCandidateValidationStatus.valueOf(candidate.getValidationStatus()));
        vo.setWarnings(fromJsonList(candidate.getWarnings()));
        vo.setValidationDetail(candidate.getValidationDetail());
        vo.setSolutionAgreement(candidate.getSolutionAgreement());
        vo.setOracleFingerprint(candidate.getOracleFingerprint());
        vo.setDiscriminationScore(candidate.getDiscriminationScore());
        vo.setSaved(Boolean.TRUE.equals(candidate.getSaved()));
        vo.setPromoted(Boolean.TRUE.equals(candidate.getPromoted()));
        vo.setPromotedCaseIndex(candidate.getPromotedCaseIndex());
        vo.setReviewedBy(candidate.getReviewedBy());
        vo.setReviewedAt(candidate.getReviewedAt());
        return vo;
    }

    private CreateAiTestGenerationVO toCreateResponse(AiTestGenerationEntity generation) {
        CreateAiTestGenerationVO response = new CreateAiTestGenerationVO();
        response.setGenerationId(generation.getId());
        response.setProblemId(generation.getProblemKey());
        response.setStatus(AiGenerationStatus.valueOf(generation.getStatus()));
        response.setRequestedCount(generation.getRequestedCount());
        response.setCreatedAt(generation.getCreatedAt());
        return response;
    }

    private CreateAiTestGenerationDTO copyRequest(CreateAiTestGenerationDTO source) {
        CreateAiTestGenerationDTO copy = new CreateAiTestGenerationDTO();
        copy.setCaseCount(source.getCaseCount());
        copy.setStrategy(source.getStrategy());
        copy.setCategories(source.getCategories() == null ? List.of() : List.copyOf(source.getCategories()));
        copy.setAvoidExistingCases(source.getAvoidExistingCases());
        copy.setSeed(source.getSeed());
        copy.setAdditionalRequirements(source.getAdditionalRequirements());
        return copy;
    }

    private String requestHash(ProblemEntity problem, CreateAiTestGenerationDTO request) {
        return sha256(problemVersionHash(problem) + "|" + request.getCaseCount() + "|" + request.getStrategy()
                + "|" + String.join(",", request.getCategories()) + "|" + request.getAvoidExistingCases()
                + "|" + request.getSeed() + "|" + request.getAdditionalRequirements());
    }

    private String problemVersionHash(ProblemEntity problem) {
        return sha256(String.join("|",
                nullToEmpty(problem.getProblemKey()),
                nullToEmpty(problem.getTitle()),
                nullToEmpty(problem.getDescription()),
                nullToEmpty(problem.getInputDescription()),
                nullToEmpty(problem.getOutputDescription()),
                nullToEmpty(problem.getConstraintsText()),
                nullToEmpty(problem.getSampleInput()),
                nullToEmpty(problem.getSampleOutput()),
                String.valueOf(problem.getUpdatedAt())
        ));
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    String normalizeInput(String value) {
        return TestCaseInputNormalizer.normalizeLineEndings(value);
    }

    private boolean isValidUtf8(String value) {
        try {
            StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(value));
            return true;
        } catch (CharacterCodingException ex) {
            return false;
        }
    }

    private String normalizeIdempotencyKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.length() > 128) {
            throw new BusinessException(400, "Idempotency-Key is too long");
        }
        return normalized;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed to serialize generation data", ex);
        }
    }

    private <T> T fromJson(String value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Stored generation JSON is invalid", ex);
        }
    }

    private List<String> fromJsonList(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(value, new TypeReference<>() { });
        } catch (JacksonException ex) {
            return List.of("Stored generation metadata could not be parsed");
        }
    }

    private Map<String, Object> readObject(String value) {
        if (value == null || value.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(value, new TypeReference<>() { });
        } catch (JacksonException ex) {
            return new LinkedHashMap<>();
        }
    }

    private String violationText(InputSpecValidator.Violation violation) {
        return violation.location() + ": " + violation.message();
    }

    private String trimAudit(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > properties.getMaxResponseBytes()
                ? value.substring(0, properties.getMaxResponseBytes())
                : value;
    }

    private String safeMessage(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return "AI input generation failed";
        }
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }

    private String compactUuid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record ExistingInputs(
            Set<String> canonicalInputs,
            AiTestCaseAgentClient.ExistingSummary summary
    ) {
    }

    private record GeneratedBatch(
            List<AiTestCaseAgentClient.GeneratedCandidate> candidates,
            boolean partial
    ) {
    }
}
