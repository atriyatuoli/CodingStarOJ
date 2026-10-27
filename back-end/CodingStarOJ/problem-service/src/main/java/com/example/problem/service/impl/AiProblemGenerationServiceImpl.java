package com.example.problem.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.CreateAiProblemGenerationDTO;
import com.example.pojo.dto.ProblemMetadataDTO;
import com.example.pojo.dto.PublishAiProblemGenerationDTO;
import com.example.pojo.dto.SaveProblemDTO;
import com.example.pojo.dto.SaveProblemSolutionDTO;
import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.entity.AiProblemGenerationEntity;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.vo.AiProblemGenerationPublicationVO;
import com.example.pojo.vo.AiProblemGenerationPreviewVO;
import com.example.pojo.vo.AiProblemGenerationSampleVO;
import com.example.pojo.enums.AiProblemGenerationStatus;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemStatementFormat;
import com.example.pojo.vo.AiProblemGenerationVO;
import com.example.pojo.vo.CreateAiProblemGenerationVO;
import com.example.pojo.vo.AiProblemGenerationHealthVO;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemMetadataVO;
import com.example.pojo.vo.ProblemSolutionVO;
import com.example.pojo.vo.ProblemTagVO;
import com.example.problem.ai.AiProblemGenerationAgentClient;
import com.example.problem.mapper.AiProblemGenerationMapper;
import com.example.problem.service.AiProblemGenerationService;
import com.example.problem.service.ProblemMetadataService;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ProblemSolutionService;
import com.example.problem.service.ProblemTestCaseService;

import com.example.judge.api.SandboxExecutionService;
import com.example.clients.judge.ExecutionRequestException;
import com.example.clients.judge.SandboxSlots;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

@Service
@RequiredArgsConstructor
@Slf4j
public class AiProblemGenerationServiceImpl implements AiProblemGenerationService {
    private static final Set<String> ACTIVE = Set.of("QUEUED", "GENERATING", "VALIDATING");
    private static final Set<String> WORKING = Set.of("GENERATING", "VALIDATING");
    private static final int MAX_TOPIC_LENGTH = 1000;
    private static final int MAX_REQUIREMENTS_LENGTH = 2000;
    private static final int MIN_TESTS = 8;
    private static final int MAX_TESTS = 30;
    private static final int MAX_DETERMINISTIC_REPAIR_ROUNDS = 2;

    private final AiProblemGenerationMapper generationMapper;
    private final AiProblemGenerationAgentClient agentClient;
    private final ProblemService problemService;
    private final ProblemMetadataService metadataService;
    private final ProblemSolutionService solutionService;
    private final ProblemTestCaseService testCaseService;
    private final CurrentUserAccess userService;
    private final AiGenerationProperties properties;
    private final ObjectMapper objectMapper;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots sandboxSlots;
    /** Process-local identity; every execution attempt gets a unique owner suffix. */
    private final String workerInstanceId = "ai-problem-worker-" + UUID.randomUUID();
    @Resource(name = "aiProblemGenerationExecutor")
    private ExecutorService executor;

    @Override
    public AiProblemGenerationHealthVO health() {
        boolean agentReady;
        try {
            agentReady = agentClient.isHealthy();
        } catch (RuntimeException ex) {
            log.warn("AI agent health check failed", ex);
            agentReady = false;
        }
        if (!agentReady) {
            return new AiProblemGenerationHealthVO("DOWN", "AI 暂不可用");
        }

        try {
            // Creating a whole-problem task also needs the judge sandbox: the worker must
            // compile and execute the validator, reference solutions and hidden cases.
            // Keep this check on the teacher-facing health endpoint so "UP" never means
            // that only the LLM is reachable while Docker is broken.
            sandbox.requireReady();
            return new AiProblemGenerationHealthVO("UP", "AI 与判题沙箱均可用");
        } catch (RuntimeException ex) {
            log.warn("AI problem generation sandbox health check failed", ex);
            return new AiProblemGenerationHealthVO("DOWN", "判题沙箱暂不可用");
        }
    }

    @PostConstruct
    void recoverQueuedTasks() {
        try {
            recoverQueuedTasksFromDatabase();
        } catch (RuntimeException ex) {
            // Database availability should not prevent the web application from starting. The next deployment or an administrator can retry queued tasks.
            log.warn("Unable to recover AI problem generation tasks during startup", ex);
        }
    }

    private void recoverQueuedTasksFromDatabase() {
        // Never kill another live application instance merely because this process
        // started.  Only an actually expired lease may be fenced and closed.
        List<AiProblemGenerationEntity> working = generationMapper.selectList(Wrappers.<AiProblemGenerationEntity>lambdaQuery()
                .in(AiProblemGenerationEntity::getStatus, List.of("GENERATING", "VALIDATING")));
        for (AiProblemGenerationEntity item : working) {
            try {
                generationMapper.failExpired(item.getId(), "Generation interrupted after worker lease expired");
            } catch (RuntimeException ex) {
                // One corrupt/orphaned row must not prevent the remaining queue from
                // being considered.  The next recovery/reaper pass can retry it.
                log.warn("Unable to fence expired AI problem generation {}", item.getId(), ex);
            }
        }
        List<AiProblemGenerationEntity> queued = generationMapper.selectList(Wrappers.<AiProblemGenerationEntity>lambdaQuery()
                .eq(AiProblemGenerationEntity::getStatus, "QUEUED").orderByAsc(AiProblemGenerationEntity::getCreatedAt));
        for (AiProblemGenerationEntity item : queued) {
            try { executor.execute(() -> execute(item.getId())); }
            catch (RejectedExecutionException ex) {
                try {
                    generationMapper.failQueued(item.getId(), "AI problem generation queue is full after restart");
                } catch (RuntimeException failure) {
                    log.warn("Unable to fail queued AI problem generation {}", item.getId(), failure);
                }
            }
        }
    }

    @Override
    public synchronized CreateAiProblemGenerationVO create(CreateAiProblemGenerationDTO request, String idempotencyKey) {
        normalize(request);
        Long userId = userService.requireCurrentUser().userId();
        String key = normalizeIdempotencyKey(idempotencyKey);
        String hash = requestHash(request);
        if (key != null) {
            AiProblemGenerationEntity existing = generationMapper.selectOne(Wrappers.<AiProblemGenerationEntity>lambdaQuery()
                    .eq(AiProblemGenerationEntity::getUserId, userId)
                    .eq(AiProblemGenerationEntity::getIdempotencyKey, key));
            if (existing != null) {
                if (!hash.equals(existing.getRequestHash())) throw new BusinessException(409, "Idempotency-Key was already used with different parameters");
                return new CreateAiProblemGenerationVO(existing.getId(), status(existing.getStatus()), existing.getRequestedTestCount(), existing.getCreatedAt());
            }
        }
        Long active = generationMapper.selectCount(Wrappers.<AiProblemGenerationEntity>lambdaQuery()
                .eq(AiProblemGenerationEntity::getUserId, userId).in(AiProblemGenerationEntity::getStatus, ACTIVE));
        if (active > 0) throw new BusinessException(409, "An AI problem generation task is already running");
        // Idempotent replays above remain available even if an external dependency has
        // gone down. A genuinely new task is never accepted unless both execution
        // prerequisites are ready now.
        requireGenerationPrerequisites();

        AiProblemGenerationEntity entity = new AiProblemGenerationEntity();
        entity.setId("apg_" + UUID.randomUUID().toString().replace("-", ""));
        entity.setUserId(userId);
        entity.setStatus(AiProblemGenerationStatus.QUEUED.name());
        entity.setStage("QUEUED");
        entity.setTopicHint(request.getTopicHint());
        entity.setDifficulty(request.getDifficulty());
        entity.setTargetLanguages(String.join(",", request.getTargetLanguages()));
        entity.setRequestedTestCount(request.getTestCaseCount());
        entity.setAdditionalRequirements(request.getAdditionalRequirements());
        entity.setSeedValue(request.getSeed());
        entity.setIdempotencyKey(key);
        entity.setRequestHash(hash);
        entity.setCreatedAt(LocalDateTime.now());
        generationMapper.insert(entity);
        try { executor.execute(() -> execute(entity.getId())); }
        catch (RejectedExecutionException ex) {
            generationMapper.failQueued(entity.getId(), "AI problem generation queue is full");
            throw new BusinessException(503, "AI problem generation queue is full");
        }
        return new CreateAiProblemGenerationVO(entity.getId(), AiProblemGenerationStatus.QUEUED, entity.getRequestedTestCount(), entity.getCreatedAt());
    }

    private void requireGenerationPrerequisites() {
        try {
            sandbox.requireReady();
        } catch (RuntimeException ex) {
            log.warn("AI problem generation Docker readiness check failed: {}", ex.getMessage());
            throw new BusinessException(503,
                    "Judge sandbox is unavailable; check Docker Engine and the runner image");
        }
        agentClient.requireReady();
    }

    @Override
    public AiProblemGenerationVO get(String generationId) {
        AiProblemGenerationEntity entity = require(generationId);
        Long userId = userService.requireCurrentUser().userId();
        if (!userId.equals(entity.getUserId())) throw new BusinessException(404, "AI problem generation task not found");
        AiProblemGenerationVO view = new AiProblemGenerationVO();
        view.setGenerationId(entity.getId()); view.setStatus(status(entity.getStatus())); view.setStage(entity.getStage());
        view.setTopicHint(entity.getTopicHint()); view.setDifficulty(entity.getDifficulty()); view.setRequestedTestCount(entity.getRequestedTestCount());
        view.setProblemKey(entity.getProblemKey()); view.setProblemId(entity.getProblemId());
        view.setVersion(entity.getCandidateVersion());
        view.setPreview(buildPreview(entity));
        view.setValidationSummary(validationSummary(entity));
        // Keep the legacy field as a bounded, human-readable summary.  The raw
        // package remains server-side only and is never serialized to the client.
        view.setValidationReport(validationSummary(entity));
        view.setErrorMessage(entity.getErrorMessage()); view.setCreatedAt(entity.getCreatedAt()); view.setStartedAt(entity.getStartedAt()); view.setFinishedAt(entity.getFinishedAt());
        return view;
    }

    /**
     * Publishes the already validated draft.  This is intentionally a separate
     * command from generation: a successful worker can only produce
     * REVIEW_REQUIRED, never a public problem.
     */
    @Transactional
    @Override
    public AiProblemGenerationPublicationVO publish(
            String generationId,
            PublishAiProblemGenerationDTO request,
            String idempotencyKey
    ) {
        if (generationId == null || generationId.isBlank()) {
            throw new BusinessException(400, "generationId is required");
        }
        var caller = userService.requireCurrentUser();
        AiProblemGenerationEntity entity = generationMapper.lockById(generationId);
        if (entity == null || !Objects.equals(caller.userId(), entity.getUserId())) {
            throw new BusinessException(404, "AI problem generation task not found");
        }
        if (request == null || !request.isConfirm()) {
            throw new BusinessException(400, "confirm must be true");
        }

        String expectedVersion = entity.getCandidateVersion();
        String suppliedVersion = request.getVersion() == null ? null : request.getVersion().trim();
        if (expectedVersion == null || expectedVersion.isBlank()
                || suppliedVersion == null || !expectedVersion.equals(suppliedVersion)) {
            throw new BusinessException(409, "Candidate version is stale; refresh the review before publishing");
        }

        String publicationKey = normalizeIdempotencyKey(idempotencyKey);
        if (publicationKey == null) {
            publicationKey = "publish-" + generationId + "-" + expectedVersion;
        }
        if (entity.getPublicationIdempotencyKey() != null
                && !entity.getPublicationIdempotencyKey().equals(publicationKey)) {
            throw new BusinessException(409, "A different publication request is already in progress");
        }

        AiProblemGenerationStatus current = status(entity.getStatus());
        // A retry is idempotent only when it confirms the same reviewed version
        // with the same publication key.
        if (current == AiProblemGenerationStatus.PUBLISHED) {
            return publication(entity);
        }
        if (current != AiProblemGenerationStatus.REVIEW_REQUIRED) {
            throw new BusinessException(409, "AI problem generation is not awaiting publication");
        }
        if (entity.getProblemKey() == null || entity.getProblemKey().isBlank()) {
            throw new BusinessException(409, "Generated problem is not materialized");
        }

        // Hold the problem row lock while comparing the reviewed database
        // snapshot and changing visibility. Existing mutation services take the
        // same row lock before their writes, so a concurrent edit cannot slip
        // between the version check and publication.
        ProblemEntity problem = problemService.lockProblemForUpdate(entity.getProblemKey());
        if (problem == null
                || Boolean.TRUE.equals(problem.getArchived())
                || !"DRAFT".equals(problem.getPublicationStatus())
                || !problemService.hasActiveReferenceSolution(problem.getId())) {
            throw new BusinessException(409, "Generated problem is not ready for publication");
        }
        String currentVersion = materializedCandidateVersion(entity, entity.getProblemKey());
        if (!expectedVersion.equals(currentVersion)) {
            throw new BusinessException(409,
                    "Candidate content changed after validation; regenerate or revalidate before publishing");
        }

        // Both updates participate in this transaction. A failure in either
        // direction rolls back the visibility change, so there is no half-published
        // task/problem pair.
        if (!problemService.publishProblem(entity.getProblemKey())) {
            throw new BusinessException(409, "Problem was not published");
        }
        LocalDateTime now = LocalDateTime.now();
        int updated = generationMapper.update(null, Wrappers.<AiProblemGenerationEntity>lambdaUpdate()
                .eq(AiProblemGenerationEntity::getId, entity.getId())
                .eq(AiProblemGenerationEntity::getStatus, AiProblemGenerationStatus.REVIEW_REQUIRED.name())
                .eq(AiProblemGenerationEntity::getCandidateVersion, expectedVersion)
                .set(AiProblemGenerationEntity::getStatus, AiProblemGenerationStatus.PUBLISHED.name())
                .set(AiProblemGenerationEntity::getStage, "PUBLICATION")
                .set(AiProblemGenerationEntity::getPublicationIdempotencyKey, publicationKey)
                .set(AiProblemGenerationEntity::getPublishedBy, caller.userId())
                .set(AiProblemGenerationEntity::getPublishedAt, now)
                .set(AiProblemGenerationEntity::getFinishedAt, now));
        if (updated != 1) {
            throw new BusinessException(409, "Generation changed while publishing; retry");
        }
        entity.setStatus(AiProblemGenerationStatus.PUBLISHED.name());
        entity.setStage("PUBLICATION");
        entity.setPublicationIdempotencyKey(publicationKey);
        entity.setPublishedBy(caller.userId());
        entity.setPublishedAt(now);
        entity.setFinishedAt(now);
        return publication(entity);
    }
    void execute(String generationId) {
        WorkerClaim claim;
        try {
            claim = claimTask(generationId);
        } catch (StaleWorkerException ex) {
            log.debug("AI problem generation {} could not establish a worker claim", generationId);
            return;
        }
        if (claim == null) return;

        try {
            AiProblemGenerationEntity entity = claim.entity();
            CreateAiProblemGenerationDTO request = request(entity);
            transition(claim, AiProblemGenerationStatus.GENERATING, "GENERATE");
            AiProblemGenerationAgentClient.GeneratedPackage pack = agentClient.generate(request);
            ProblemAdminVO problem;
            int deterministicRepairRounds = 0;
            while (true) {
                assertLease(claim);
                updateGeneratedPackage(claim, pack);
                transition(claim, AiProblemGenerationStatus.VALIDATING, "MATERIALIZE");
                assertLease(claim);
                try {
                    problem = materialize(pack, request, claim);
                    break;
                } catch (BusinessException ex) {
                    DeterministicRepairInstruction instruction = deterministicRepairInstruction(ex);
                    if (instruction == null
                            || deterministicRepairRounds >= MAX_DETERMINISTIC_REPAIR_ROUNDS) {
                        throw ex;
                    }
                    deterministicRepairRounds++;
                    transition(claim, AiProblemGenerationStatus.GENERATING, "DETERMINISTIC_REPAIR");
                    assertLease(claim);
                    log.info("Requesting bounded deterministic repair {} for AI generation {} ({})",
                            deterministicRepairRounds, generationId, instruction.code());
                    pack = agentClient.repair(
                            request,
                            pack,
                            instruction.issues(),
                            instruction.repairGuidance(),
                            instruction.repairTargets()
                    );
                    assertLease(claim);
                    // materialize() archived the rejected partial draft. Keep the semantic
                    // package intact while guaranteeing that the repaired draft cannot collide
                    // with the archived key from the previous attempt.
                    pack = withRetryProblemKey(pack, generationId, deterministicRepairRounds);
                }
            }
            assertLease(claim);
            if (problem == null || problem.getId() == null || problem.getId().isBlank()) {
                throw new BusinessException(422, "Generated problem was not materialized");
            }
            ProblemEntity persisted = problemService.getProblemEntityIncludingArchived(problem.getId());
            if (persisted == null || persisted.getId() == null) {
                throw new BusinessException(422, "Materialized problem cannot be reloaded");
            }
            String version = materializedCandidateVersion(entity, problem.getId());
            completeReview(claim, problem.getId(), persisted.getId(), version);
        } catch (StaleWorkerException ex) {
            // A newer claim has fenced this worker.  In particular, do not write
            // FAILED after another worker has already produced a newer result.
            log.info("Discarding stale AI problem generation worker for {}", generationId);
        } catch (Exception ex) {
            try {
                failClaimed(claim, safeMessage(ex));
            } catch (StaleWorkerException stale) {
                log.info("Failure from stale AI problem generation worker ignored for {}", generationId);
            }
        }
    }

    private ProblemAdminVO materialize(AiProblemGenerationAgentClient.GeneratedPackage pack, CreateAiProblemGenerationDTO request, WorkerClaim claim) {
        SaveProblemDTO problemRequest = new SaveProblemDTO();
        var problem = pack.problem();
        problemRequest.setProblemKey(problem.path("problemKey").asText());
        problemRequest.setTitle(problem.path("title").asText());
        problemRequest.setStatementFormat(ProblemStatementFormat.valueOf(problem.path("statementFormat").asText()));
        problemRequest.setStatementContent(problem.path("statementContent").asText());
        problemRequest.setDescription(problem.path("description").asText());
        problemRequest.setInputDescription(problem.path("inputDescription").asText());
        problemRequest.setOutputDescription(problem.path("outputDescription").asText());
        problemRequest.setConstraints(problem.path("constraints").asText());
        problemRequest.setSampleInput(problem.path("sampleInput").asText());
        problemRequest.setSampleOutput(problem.path("sampleOutput").asText());
        problemRequest.setTimeLimitMs(problem.path("timeLimitMs").asLong());
        problemRequest.setMemoryLimitMb(problem.path("memoryLimitMb").asLong());
        List<Language> languages = new ArrayList<>();
        problem.path("supportedLanguages").forEach(node -> languages.add(Language.valueOf(node.asText())));
        problemRequest.setSupportedLanguages(languages);
        ProblemAdminVO created = null;
        try {
            assertLease(claim);
            created = problemService.createProblemDraft(problemRequest);
            assertLease(claim);
            List<com.example.pojo.vo.ProblemSampleVO> samples = pack.samples().stream().map(sample -> {
                com.example.pojo.vo.ProblemSampleVO view = new com.example.pojo.vo.ProblemSampleVO();
                view.setInputData(sample.inputData());
                view.setOutputData(sample.outputData());
                return view;
            }).toList();
            problemService.addSampleCases(created.getId(), samples);
            assertLease(claim);
            ProblemMetadataDTO metadata = new ProblemMetadataDTO();
            metadata.setDifficulty(request.getDifficulty()); metadata.setTagCodes(List.of());
            metadataService.updateMetadata(created.getId(), metadata);
            ProblemEntity entity = problemService.getProblemEntity(created.getId());

            List<AiProblemGenerationAgentClient.GeneratedSolution> solutions = pack.solutions().stream()
                    .sorted(Comparator.comparing(item -> item.role().equals("PRIMARY") ? 0 : 1))
                    .toList();
            if (solutions.size() < 2) throw new BusinessException(422, "At least two independently reviewed solutions are required");
            // Activate the primary solution first. It must pass the sample before any hidden
            // case can be materialized. Additional solutions are checked after hidden answers exist.
            AiProblemGenerationAgentClient.GeneratedSolution primary = solutions.getFirst();
            SaveProblemSolutionDTO primaryRequest = new SaveProblemSolutionDTO();
            primaryRequest.setLanguage(Language.valueOf(primary.language()));
            primaryRequest.setSourceCode(primary.sourceCode());
            solutionService.save(created.getId(), primaryRequest);
            assertLease(claim);
            if (!problemService.hasActiveReferenceSolution(entity.getId())) {
                throw new BusinessException(422, "Reference solution was not activated");
            }
            // Validate every model-generated input with an executable C++17 validator before
            // any hidden test case is persisted. InputSpec is useful but cannot express all
            // semantic rules, so the validator is the authoritative XCPC-style legality gate.
            validateWithExecutableValidator(entity, pack.validator(), pack.samples(), pack.testCases(), problemRequest.getTimeLimitMs(), problemRequest.getMemoryLimitMb(), claim);
            assertLease(claim);
            // Generate official expected outputs through the active reference solution.
            for (AiProblemGenerationAgentClient.GeneratedTestCase test : pack.testCases()) {
                assertLease(claim);
                SaveProblemTestCaseDTO testRequest = new SaveProblemTestCaseDTO();
                testRequest.setInputData(test.inputData());
                testCaseService.create(created.getId(), testRequest);
            }
            // Re-save every remaining solution after hidden cases exist. This is the authoritative
            // cross-language/differential agreement gate.
            for (int i = 1; i < solutions.size(); i++) {
                assertLease(claim);
                SaveProblemSolutionDTO solutionRequest = new SaveProblemSolutionDTO();
                solutionRequest.setLanguage(Language.valueOf(solutions.get(i).language()));
                solutionRequest.setSourceCode(solutions.get(i).sourceCode());
                solutionService.save(created.getId(), solutionRequest);
            }
            return problemService.getProblemForManagement(created.getId());
        } catch (Exception ex) {
            if (created != null && created.getId() != null) {
                try { problemService.archiveProblem(created.getId()); } catch (Exception ignored) { }
            }
            throw ex;
        }
    }

    private void validateWithExecutableValidator(
            ProblemEntity problem,
            AiProblemGenerationAgentClient.GeneratedValidator validator,
            List<AiProblemGenerationAgentClient.GeneratedSample> samples,
            List<AiProblemGenerationAgentClient.GeneratedTestCase> testCases,
            long timeLimitMs,
            long memoryLimitMb,
            WorkerClaim claim
    ) {
        try {
            sandboxSlots.call(() -> {
                var attempt = new SandboxExecutionService.ExecutionAttempt(
                        "problem-validator-" + claim.generationId(), null, String.valueOf(claim.fencingToken()));
                SandboxExecutionService.Compilation compilation = sandbox.compile(
                        attempt,
                        Language.CPP17,
                        validator.sourceCode()
                );
                if (!compilation.success() || compilation.program() == null) {
                    String detail = compilation.diagnostics();
                    if (detail == null || detail.isBlank()) detail = compilation.message();
                    String suffix = detail == null || detail.isBlank()
                            ? ""
                            : ": " + detail.substring(0, Math.min(detail.length(), 1000));
                    throw new BusinessException(422,
                            "Generated input validator failed to compile" + suffix);
                }
                List<String> inputs = new ArrayList<>();
                if (samples != null) samples.forEach(item -> inputs.add(item.inputData()));
                testCases.forEach(item -> inputs.add(item.inputData()));
                for (int index = 0; index < inputs.size(); index++) {
                    assertLease(claim);
                    SandboxExecutionService.RunResult run = sandbox.run(
                            attempt,
                            compilation.program(),
                            inputs.get(index),
                            Math.min(Math.max(100, timeLimitMs), 3000),
                            Math.min(Math.max(16, memoryLimitMb), 512)
                    );
                    if (!run.trustedMetrics() || run.timedOut() || run.memoryExceeded()
                            || run.outputExceeded() || run.exitCode() != 0) {
                        throw new BusinessException(422,
                                "Generated input validator rejected case " + index);
                    }
                }
                return null;
            });
        } catch (BusinessException ex) {
            throw ex;
        } catch (ExecutionRequestException ex) {
            throw new BusinessException(503, ex.getRemoteState() == ExecutionRequestException.RemoteState.UNKNOWN
                    ? "Validator sandbox remote state is unknown" : "Validator sandbox is unavailable");
        } catch (Exception ex) {
            throw new BusinessException(503, "Validator sandbox is unavailable");
        }
    }

    private DeterministicRepairInstruction deterministicRepairInstruction(BusinessException failure) {
        if (failure.getCode() != 422 || failure.getMessage() == null) return null;
        String message = failure.getMessage();
        if (message.startsWith("Solution output does not match sample")) {
            return new DeterministicRepairInstruction(
                    "PUBLIC_SAMPLE_MISMATCH",
                    List.of("Deterministic sandbox execution found that at least one public sample output does not match the generated reference solution."),
                    "Recompute every public sample, legacy sampleInput/sampleOutput field, and statement example explanation. Also re-check the reference solutions against the clarified statement.",
                    List.of("DRAFT", "SOLUTIONS")
            );
        }
        if (message.startsWith("Solution failed to compile")) {
            return new DeterministicRepairInstruction(
                    "SOLUTION_COMPILE_FAILURE",
                    List.of("At least one generated reference solution failed compilation in the authoritative Java Docker sandbox."),
                    "Replace the complete requested solution matrix with compilable programs that implement the stated algorithm and preserve independent PRIMARY/INDEPENDENT roles.",
                    List.of("SOLUTIONS")
            );
        }
        if (message.startsWith("Solution failed to run on sample")) {
            return new DeterministicRepairInstruction(
                    "SOLUTION_SAMPLE_RUNTIME_FAILURE",
                    List.of("At least one generated reference solution failed while executing a public sample in the authoritative Java Docker sandbox."),
                    "Re-check public sample legality and replace any solution that cannot safely handle every stated sample.",
                    List.of("DRAFT", "SOLUTIONS")
            );
        }        if (message.startsWith("Solution exceeded") && message.contains("sample")) {
            return new DeterministicRepairInstruction(
                    "SOLUTION_SAMPLE_RESOURCE_FAILURE",
                    List.of("At least one generated reference solution exceeded an authoritative resource limit while executing a public sample."),
                    "Keep the public samples legal and replace the solution matrix with implementations that satisfy the stated complexity and resource limits.",
                    List.of("DRAFT", "SOLUTIONS")
            );
        }
        if (message.startsWith("Solution ") && message.contains("judge case")) {
            return new DeterministicRepairInstruction(
                    "REFERENCE_SOLUTION_DISAGREEMENT",
                    List.of("The independently generated reference solutions disagreed or one failed on an authoritative hidden candidate test."),
                    "Replace the complete requested solution matrix. Re-derive the algorithm carefully and make every PRIMARY/INDEPENDENT program agree on all retained adversarial tests; do not weaken or remove test cases.",
                    List.of("SOLUTIONS")
            );
        }
        if (message.startsWith("Generated input validator failed to compile")) {
            return new DeterministicRepairInstruction(
                    "VALIDATOR_COMPILE_FAILURE",
                    List.of("The generated C++17 input validator failed compilation in the authoritative Java Docker sandbox."),
                    "Replace the validator with one complete compilable C++17 program that accepts exactly the legal input language and prints no answer.",
                    List.of("VALIDATOR")
            );
        }
        if (message.startsWith("Generated input validator rejected case")) {
            return new DeterministicRepairInstruction(
                    "VALIDATOR_CASE_REJECTION",
                    List.of("The executable validator rejected at least one generated public sample or hidden candidate input."),
                    "Reconcile the statement/InputSpec, executable validator, public samples, and generated test inputs so every retained input is legal under one consistent specification.",
                    List.of("DRAFT", "VALIDATOR", "TEST_CASES")
            );
        }
        if (message.startsWith("Reference solution")) {
            return new DeterministicRepairInstruction(
                    "REFERENCE_SOLUTION_DISAGREEMENT",
                    List.of("The authoritative expected-output gate found a generated reference-solution failure or disagreement on candidate tests."),
                    "Re-check the complete solution matrix and adversarial test inputs. Preserve only solutions and tests that agree with the clarified problem semantics.",
                    List.of("SOLUTIONS", "TEST_CASES")
            );
        }
        return null;
    }

    private AiProblemGenerationAgentClient.GeneratedPackage withRetryProblemKey(
            AiProblemGenerationAgentClient.GeneratedPackage pack,
            String generationId,
            int repairRound
    ) {
        ObjectNode problem = ((ObjectNode) pack.problem()).deepCopy();
        String original = problem.path("problemKey").asText("ai-problem");
        String token = generationId == null
                ? "task"
                : generationId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (token.isBlank()) token = "task";
        token = token.substring(Math.max(0, token.length() - 8));
        String suffix = "-r" + repairRound + "-" + token;
        int baseLimit = Math.max(1, 64 - suffix.length());
        String base = original.substring(0, Math.min(original.length(), baseLimit))
                .replaceAll("-+$", "");
        if (base.isBlank()) base = "ai-problem";
        problem.put("problemKey", base + suffix);
        return new AiProblemGenerationAgentClient.GeneratedPackage(
                problem,
                pack.samples(),
                pack.inputSpec(),
                pack.solutionPlan(),
                pack.correctnessEvidence(),
                pack.validator(),
                pack.solutions(),
                pack.testCases(),
                pack.review(),
                pack.meta()
        );
    }

    private void normalize(CreateAiProblemGenerationDTO request) {
        if (request == null) throw new BusinessException(400, "request body is required");
        if (request.getTopicHint() == null || request.getTopicHint().isBlank() || request.getTopicHint().length() > MAX_TOPIC_LENGTH) throw new BusinessException(400, "topicHint is invalid");
        request.setTopicHint(request.getTopicHint().trim());
        String difficulty = request.getDifficulty() == null ? "MEDIUM" : request.getDifficulty().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("EASY", "MEDIUM", "HARD").contains(difficulty)) throw new BusinessException(400, "difficulty is invalid");
        request.setDifficulty(difficulty);
        List<String> languages = request.getTargetLanguages() == null || request.getTargetLanguages().isEmpty() ? List.of("CPP17", "JAVA21") : request.getTargetLanguages();
        LinkedHashSet<String> normalized = new LinkedHashSet<>(); for (String value : languages) { if (value == null) throw new BusinessException(400, "targetLanguages contains null"); normalized.add(value.trim().toUpperCase(Locale.ROOT)); }
        if (normalized.stream().anyMatch(value -> !Set.of("CPP17", "JAVA21").contains(value))) throw new BusinessException(400, "targetLanguages contains unsupported language");
        request.setTargetLanguages(new ArrayList<>(normalized));
        if (request.getTestCaseCount() == null) request.setTestCaseCount(10);
        if (request.getTestCaseCount() < MIN_TESTS || request.getTestCaseCount() > Math.min(MAX_TESTS, Math.max(MIN_TESTS, properties.getMaxCaseCount()))) throw new BusinessException(400, "testCaseCount must be between 8 and configured maximum");
        String requirements = request.getAdditionalRequirements() == null ? "" : request.getAdditionalRequirements().trim();
        if (requirements.length() > MAX_REQUIREMENTS_LENGTH) throw new BusinessException(400, "additionalRequirements is too long");
        request.setAdditionalRequirements(requirements);
    }

    private CreateAiProblemGenerationDTO request(AiProblemGenerationEntity entity) {
        CreateAiProblemGenerationDTO request = new CreateAiProblemGenerationDTO(); request.setTopicHint(entity.getTopicHint()); request.setDifficulty(entity.getDifficulty()); request.setTargetLanguages(List.of(entity.getTargetLanguages().split(","))); request.setTestCaseCount(entity.getRequestedTestCount()); request.setAdditionalRequirements(entity.getAdditionalRequirements()); request.setSeed(entity.getSeedValue()); return request;
    }

    private AiProblemGenerationPublicationVO publication(AiProblemGenerationEntity entity) {
        AiProblemGenerationPublicationVO result = new AiProblemGenerationPublicationVO();
        result.setGenerationId(entity.getId());
        result.setStatus(status(entity.getStatus()));
        result.setProblemKey(entity.getProblemKey());
        result.setProblemId(entity.getProblemId());
        result.setVersion(entity.getCandidateVersion());
        return result;
    }

    /** Build a teacher-safe preview; source programs, validators and hidden cases stay server-side. */
    private AiProblemGenerationPreviewVO buildPreview(AiProblemGenerationEntity entity) {
        AiProblemGenerationStatus current = status(entity.getStatus());
        if (current != AiProblemGenerationStatus.REVIEW_REQUIRED && current != AiProblemGenerationStatus.PUBLISHED) {
            return null;
        }
        if (entity.getPackageJson() == null || entity.getPackageJson().isBlank()) return null;
        try {
            JsonNode root = objectMapper.readTree(entity.getPackageJson());
            JsonNode problem = root.path("problem");
            if (!problem.isObject()) return null;
            AiProblemGenerationPreviewVO preview = new AiProblemGenerationPreviewVO();
            preview.setTitle(problem.path("title").asText(""));
            preview.setStatement(problem.path("statementContent").asText(""));
            preview.setDescription(problem.path("description").asText(""));
            preview.setInputDescription(problem.path("inputDescription").asText(""));
            preview.setOutputDescription(problem.path("outputDescription").asText(""));
            preview.setConstraints(problem.path("constraints").asText(""));
            List<AiProblemGenerationSampleVO> samples = new ArrayList<>();
            JsonNode rawSamples = root.path("problem").path("samples");
            if (rawSamples.isArray()) {
                int index = 1;
                for (JsonNode sample : rawSamples) {
                    if (!sample.isObject()) continue;
                    AiProblemGenerationSampleVO item = new AiProblemGenerationSampleVO();
                    item.setIndex(index++);
                    item.setInputData(sample.path("inputData").asText(""));
                    item.setOutputData(sample.path("outputData").asText(""));
                    samples.add(item);
                }
            }
            preview.setSamples(samples);
            JsonNode complexity = root.path("solutionPlan").path("complexity");
            String complexityText = complexity.isTextual() ? complexity.asText() : complexity.toString();
            preview.setComplexity(limit(complexityText, 2000));
            preview.setValidationSummary(validationSummary(entity));
            return preview;
        } catch (Exception ex) {
            log.warn("Unable to build safe preview for AI generation {}", entity.getId(), ex);
            return null;
        }
    }

    private String validationSummary(AiProblemGenerationEntity entity) {
        String packageJson = entity.getPackageJson();
        if (packageJson == null || packageJson.isBlank()) return "尚未完成自动检查";
        try {
            JsonNode root = objectMapper.readTree(packageJson);
            int samples = root.path("problem").path("samples").isArray()
                    ? root.path("problem").path("samples").size() : 0;
            int tests = root.path("testCases").isArray() ? root.path("testCases").size() : 0;
            int solutions = root.path("solutions").isArray() ? root.path("solutions").size() : 0;
            return "自动检查通过：公开样例 " + samples + " 组，正式测试 " + tests
                    + " 个，程序矩阵 " + solutions + " 份；正式答案由已验证标程运行生成。";
        } catch (Exception ex) {
            return "自动检查已完成，详细摘要暂不可用";
        }
    }

    private String limit(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    String materializedCandidateVersion(AiProblemGenerationEntity generation, String problemKey) {
        ProblemEntity problem = problemService.getProblemEntityIncludingArchived(problemKey);
        StringBuilder value = new StringBuilder(4096);
        appendVersionPart(value, generation.getPackageJson());
        appendVersionPart(value, problem.getId());
        appendVersionPart(value, problem.getProblemKey());
        appendVersionPart(value, problem.getDifficulty());
        appendVersionPart(value, problem.getStatementFormat());
        appendVersionPart(value, problem.getStatementContent());
        appendVersionPart(value, problem.getTitle());
        appendVersionPart(value, problem.getDescription());
        appendVersionPart(value, problem.getInputDescription());
        appendVersionPart(value, problem.getOutputDescription());
        appendVersionPart(value, problem.getSampleInput());
        appendVersionPart(value, problem.getSampleOutput());
        appendVersionPart(value, problem.getConstraintsText());
        appendVersionPart(value, problem.getTimeLimitMs());
        appendVersionPart(value, problem.getMemoryLimitMb());
        appendVersionPart(value, problem.getSupportedLanguages());
        appendVersionPart(value, problem.getArchived());
        appendVersionPart(value, problem.getPublicationStatus());

        List<TestCaseEntity> cases = new ArrayList<>(problemService.listTestCases(problem.getId()));
        cases.sort(Comparator
                .comparing(TestCaseEntity::getCaseIndex, Comparator.nullsLast(Integer::compareTo))
                .thenComparing(TestCaseEntity::getId, Comparator.nullsLast(Long::compareTo)));
        appendVersionPart(value, cases.size());
        for (TestCaseEntity testCase : cases) {
            appendVersionPart(value, testCase.getCaseIndex());
            appendVersionPart(value, testCase.getSample());
            appendVersionPart(value, testCase.getInputData());
            appendVersionPart(value, testCase.getExpectedOutput());
        }

        List<ProblemSolutionVO> solutions = new ArrayList<>(solutionService.list(problemKey));
        solutions.sort(Comparator
                .comparing((ProblemSolutionVO item) -> item.getLanguage() == null ? "" : item.getLanguage().name())
                .thenComparing(ProblemSolutionVO::getVersion, Comparator.nullsLast(Integer::compareTo))
                .thenComparing(ProblemSolutionVO::getId, Comparator.nullsLast(Long::compareTo)));
        appendVersionPart(value, solutions.size());
        for (ProblemSolutionVO solution : solutions) {
            appendVersionPart(value, solution.getLanguage());
            appendVersionPart(value, solution.getVersion());
            appendVersionPart(value, solution.getActive());
            appendVersionPart(value, solution.getSourceCode());
        }

        ProblemMetadataVO metadata = metadataService.getMetadata(problemKey);
        if (metadata == null) {
            appendVersionPart(value, null);
        } else {
            appendVersionPart(value, metadata.getDifficulty());
            List<ProblemTagVO> tags = metadata.getTags() == null
                    ? new ArrayList<>() : new ArrayList<>(metadata.getTags());
            tags.sort(Comparator.comparing(ProblemTagVO::getCode, Comparator.nullsLast(String::compareTo)));
            appendVersionPart(value, tags.size());
            for (ProblemTagVO tag : tags) {
                appendVersionPart(value, tag.getCode());
                appendVersionPart(value, tag.getCategory());
                appendVersionPart(value, tag.getDisplayName());
            }
        }
        return sha256(value.toString());
    }

    private void appendVersionPart(StringBuilder target, Object raw) {
        String value = raw == null ? null : String.valueOf(raw);
        if (value == null) {
            target.append("-1:");
        } else {
            target.append(value.getBytes(StandardCharsets.UTF_8).length).append(':').append(value);
        }
        target.append('|');
    }
    private String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
    private AiProblemGenerationEntity require(String id) {
        AiProblemGenerationEntity entity = generationMapper.selectById(id);
        if (entity == null) throw new BusinessException(404, "AI problem generation task not found");
        return entity;
    }

    private WorkerClaim claimTask(String generationId) {
        String owner = workerInstanceId + "-" + UUID.randomUUID();
        int claimed = generationMapper.claim(generationId, owner, leaseSeconds());
        if (claimed != 1) return null;
        AiProblemGenerationEntity entity = generationMapper.selectById(generationId);
        if (entity == null || !owner.equals(entity.getLeaseOwner()) || entity.getFencingToken() == null) {
            throw new StaleWorkerException();
        }
        return new WorkerClaim(generationId, owner, entity.getFencingToken(), entity);
    }

    private void transition(WorkerClaim claim, AiProblemGenerationStatus next, String stage) {
        LocalDateTime now = LocalDateTime.now();
        var update = workerWhere(claim)
                .in(AiProblemGenerationEntity::getStatus, WORKING)
                .set(AiProblemGenerationEntity::getStatus, next.name())
                .set(AiProblemGenerationEntity::getStage, stage)
                .set(AiProblemGenerationEntity::getLeaseUntil, now.plusSeconds(leaseSeconds()));
        if (claim.entity().getStartedAt() == null) update.set(AiProblemGenerationEntity::getStartedAt, now);
        requireWorkerUpdate(update);
        claim.entity().setStatus(next.name());
        claim.entity().setStage(stage);
        if (claim.entity().getStartedAt() == null) claim.entity().setStartedAt(now);
        claim.entity().setLeaseUntil(now.plusSeconds(leaseSeconds()));
    }

    private void updateGeneratedPackage(WorkerClaim claim, AiProblemGenerationAgentClient.GeneratedPackage pack) {
        var update = workerWhere(claim)
                .in(AiProblemGenerationEntity::getStatus, WORKING)
                .set(AiProblemGenerationEntity::getPackageJson, toJson(pack))
                .set(AiProblemGenerationEntity::getCandidateVersion, null)
                .set(AiProblemGenerationEntity::getValidationReport, toJson(pack.review()))
                .set(AiProblemGenerationEntity::getStage, "GENERATE_RESULT")
                .set(AiProblemGenerationEntity::getLeaseUntil, LocalDateTime.now().plusSeconds(leaseSeconds()));
        requireWorkerUpdate(update);
        claim.entity().setPackageJson(toJson(pack));
        claim.entity().setCandidateVersion(null);
        claim.entity().setValidationReport(toJson(pack.review()));
        claim.entity().setStage("GENERATE_RESULT");
    }

    private void completeReview(WorkerClaim claim, String problemKey, Long problemId, String version) {
        LocalDateTime now = LocalDateTime.now();
        var update = workerWhere(claim)
                .eq(AiProblemGenerationEntity::getStatus, AiProblemGenerationStatus.VALIDATING.name())
                .set(AiProblemGenerationEntity::getProblemKey, problemKey)
                .set(AiProblemGenerationEntity::getProblemId, problemId)
                .set(AiProblemGenerationEntity::getCandidateVersion, version)
                .set(AiProblemGenerationEntity::getStatus, AiProblemGenerationStatus.REVIEW_REQUIRED.name())
                .set(AiProblemGenerationEntity::getStage, "REVIEW_PREPARATION")
                .set(AiProblemGenerationEntity::getFinishedAt, now)
                .set(AiProblemGenerationEntity::getLeaseOwner, null)
                .set(AiProblemGenerationEntity::getLeaseUntil, null);
        requireWorkerUpdate(update);
        AiProblemGenerationEntity entity = claim.entity();
        entity.setProblemKey(problemKey);
        entity.setProblemId(problemId);
        entity.setCandidateVersion(version);
        entity.setStatus(AiProblemGenerationStatus.REVIEW_REQUIRED.name());
        entity.setStage("REVIEW_PREPARATION");
        entity.setFinishedAt(now);
        entity.setLeaseOwner(null);
        entity.setLeaseUntil(null);
    }

    private void failClaimed(WorkerClaim claim, String message) {
        LocalDateTime now = LocalDateTime.now();
        var update = workerWhere(claim)
                .in(AiProblemGenerationEntity::getStatus, WORKING)
                .set(AiProblemGenerationEntity::getStatus, AiProblemGenerationStatus.FAILED.name())
                .set(AiProblemGenerationEntity::getStage, "FAILED")
                .set(AiProblemGenerationEntity::getErrorMessage, message)
                .set(AiProblemGenerationEntity::getFinishedAt, now)
                .set(AiProblemGenerationEntity::getLeaseOwner, null)
                .set(AiProblemGenerationEntity::getLeaseUntil, null);
        requireWorkerUpdate(update);
        claim.entity().setStatus(AiProblemGenerationStatus.FAILED.name());
        claim.entity().setStage("FAILED");
        claim.entity().setErrorMessage(message);
        claim.entity().setFinishedAt(now);
        claim.entity().setLeaseOwner(null);
        claim.entity().setLeaseUntil(null);
    }

    private void assertLease(WorkerClaim claim) {
        int renewed = generationMapper.renewLease(claim.generationId(), claim.leaseOwner(), claim.fencingToken(), leaseSeconds());
        if (renewed != 1) throw new StaleWorkerException();
        claim.entity().setLeaseUntil(LocalDateTime.now().plusSeconds(leaseSeconds()));
    }

    private LambdaUpdateWrapper<AiProblemGenerationEntity> workerWhere(WorkerClaim claim) {
        return Wrappers.<AiProblemGenerationEntity>lambdaUpdate()
                .eq(AiProblemGenerationEntity::getId, claim.generationId())
                .eq(AiProblemGenerationEntity::getLeaseOwner, claim.leaseOwner())
                .eq(AiProblemGenerationEntity::getFencingToken, claim.fencingToken());
    }

    private void requireWorkerUpdate(LambdaUpdateWrapper<AiProblemGenerationEntity> update) {
        if (generationMapper.update(null, update) != 1) throw new StaleWorkerException();
    }

    private int leaseSeconds() {
        return Math.max(30, Math.min(3600, properties.getLeaseSeconds()));
    }

    private AiProblemGenerationStatus status(String value) { try { return AiProblemGenerationStatus.valueOf(value); } catch (Exception ex) { return AiProblemGenerationStatus.FAILED; } }
    private String normalizeIdempotencyKey(String value) { if (value == null || value.isBlank()) return null; String trimmed = value.trim(); if (trimmed.length() > 128) throw new BusinessException(400, "Idempotency-Key is too long"); return trimmed; }
    private String requestHash(CreateAiProblemGenerationDTO request) { try { String value = request.getTopicHint()+"|"+request.getDifficulty()+"|"+request.getTargetLanguages()+"|"+request.getTestCaseCount()+"|"+request.getAdditionalRequirements()+"|"+request.getSeed(); return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception ex) { throw new IllegalStateException(ex); } }
    private String toJson(Object value) { try { return objectMapper.writeValueAsString(value); } catch (JacksonException ex) { return "{}"; } }
    private String safeMessage(Exception ex) { String message = ex.getMessage(); if (message == null || message.isBlank()) return "AI problem generation failed"; return message.length() > 1000 ? message.substring(0,1000) : message; }

    private record DeterministicRepairInstruction(
            String code,
            List<String> issues,
            String repairGuidance,
            List<String> repairTargets
    ) {
    }

    private record WorkerClaim(String generationId, String leaseOwner, Long fencingToken, AiProblemGenerationEntity entity) { }

    private static final class StaleWorkerException extends RuntimeException { }
}
