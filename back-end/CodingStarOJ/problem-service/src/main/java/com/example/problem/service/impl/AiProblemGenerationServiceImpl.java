package com.example.problem.service.impl;

import com.example.common.judge.CaseFiles;
import com.example.problem.ai.ProblemGenerator;
import com.example.problem.ai.task.AiTaskStore;
import com.example.problem.ai.task.QualityChecks;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.problem.ai.ReferenceFailure;
import com.example.problem.ai.DraftSamples;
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
import com.example.problem.service.ProblemTagCatalogService;
import com.example.pojo.entity.KnowledgeTagEntity;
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
import com.example.problem.ai.task.AiTaskClaim;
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

@Service
@RequiredArgsConstructor
@Slf4j
public class AiProblemGenerationServiceImpl implements AiProblemGenerationService {
    private static final Set<String> ACTIVE = Set.of("QUEUED", "GENERATING", "VALIDATING");
    private static final Set<String> WORKING = Set.of("GENERATING", "VALIDATING");
    private static final List<String> LANGUAGE_PRIORITY = List.of("CPP17", "JAVA21", "C17", "PYTHON3");
    private static final int MAX_TOPIC_LENGTH = 1000;
    private static final int MAX_REQUIREMENTS_LENGTH = 2000;
    private static final int MIN_TESTS = 8;
    private static final int MAX_TESTS = 30;
    private static final int MAX_DETERMINISTIC_REPAIR_ROUNDS = 2;

    private final AiProblemGenerationMapper generationMapper;
    private final AiProblemGenerationAgentClient agentClient;
    private final ProblemService problemService;
    private final ProblemMetadataService metadataService;
    private final ProblemTagCatalogService tagCatalog;
    private final ProblemSolutionService solutionService;
    private final ProblemTestCaseService testCaseService;
    private final CurrentUserAccess userService;
    private final AiGenerationProperties properties;
    private final ObjectMapper objectMapper;
    private final SandboxExecutionService sandbox;
    private final SandboxSlots sandboxSlots;
    private final com.example.problem.ai.task.AiTaskStore tasks;

    @Override
    public AiProblemGenerationHealthVO health() {
        boolean agentReady;
        try {
            agentReady = agentClient.isReady();
        } catch (RuntimeException ex) {
            log.warn("AI agent readiness check failed");
            agentReady = false;
        }
        if (!agentReady) {
            return new AiProblemGenerationHealthVO("DOWN", "Agent 暂不可用");
        }

        try {
            // Creating a whole-problem task also needs the judge sandbox: the worker must
            // compile and execute the validator, reference solutions and hidden cases.
            // This endpoint checks application readiness without requesting a paid model.
            sandbox.requireReady();
            return new AiProblemGenerationHealthVO("UP", "Agent 与判题沙箱已就绪，尚未验证模型能力");
        } catch (RuntimeException ex) {
            log.warn("AI problem generation sandbox readiness check failed");
            return new AiProblemGenerationHealthVO("DOWN", "判题沙箱暂不可用");
        }
    }

    @Override
    public AiProblemGenerationHealthVO probe() {
        try {
            return agentClient.isHealthy()
                    ? new AiProblemGenerationHealthVO("UP", "模型能力检查通过")
                    : new AiProblemGenerationHealthVO("DOWN", "模型能力检查失败");
        } catch (BusinessException limited) {
            throw limited;
        } catch (RuntimeException unavailable) {
            log.warn("AI model capability check failed");
            return new AiProblemGenerationHealthVO("DOWN", "模型能力检查失败");
        }
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public CreateAiProblemGenerationVO create(CreateAiProblemGenerationDTO request, String idempotencyKey) {
        return enqueue(request, idempotencyKey, false);
    }

    private CreateAiProblemGenerationVO enqueue(CreateAiProblemGenerationDTO request, String idempotencyKey, boolean retry) {
        normalize(request, retry);
        tasks.lockAdmission();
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
        AiProblemGenerationEntity entity = new AiProblemGenerationEntity();
        entity.setId("apg_" + UUID.randomUUID().toString().replace("-", ""));
        entity.setUserId(userId);
        entity.setStatus(AiProblemGenerationStatus.QUEUED.name());
        entity.setStage("WAITING_DISPATCH");
        entity.setTopicHint(request.getTopicHint());
        if (!request.getTagCodes().isEmpty()) entity.setTagCodes(String.join(",", request.getTagCodes()));
        entity.setDifficulty(request.getDifficulty());
        entity.setTargetLanguages(String.join(",", request.getTargetLanguages()));
        entity.setRequestedTestCount(request.getTestCaseCount());
        entity.setAdditionalRequirements(request.getAdditionalRequirements());
        entity.setSeedValue(request.getSeed());
        entity.setIdempotencyKey(key);
        entity.setRequestHash(hash);
        entity.setCreatedAt(LocalDateTime.now());
        generationMapper.insert(entity);
        tasks.accept(entity.getId(), "PROBLEM");
        return new CreateAiProblemGenerationVO(entity.getId(), AiProblemGenerationStatus.QUEUED, entity.getRequestedTestCount(), entity.getCreatedAt());
    }

    @Override
    public TaskPage listMine(int page) {
        var caller = userService.requireCurrentUser();
        if (caller.role() != com.example.pojo.enums.UserRole.TEACHER) throw new BusinessException(403, "Teacher role required");
        if (page < 1) throw new BusinessException(400, "Invalid task page");
        int size = 10;
        long offset = (page - 1L) * size;
        var rows = generationMapper.selectList(Wrappers.<AiProblemGenerationEntity>lambdaQuery()
                .select(AiProblemGenerationEntity::getId, AiProblemGenerationEntity::getTopicHint,
                        AiProblemGenerationEntity::getStatus, AiProblemGenerationEntity::getCreatedAt)
                .eq(AiProblemGenerationEntity::getUserId, caller.userId())
                .orderByDesc(AiProblemGenerationEntity::getCreatedAt, AiProblemGenerationEntity::getId)
                .last("LIMIT " + (size + 1) + " OFFSET " + offset));
        return new TaskPage(rows.stream().limit(size)
                .map(row -> new Summary(row.getId(), row.getTopicHint(), row.getStatus(), row.getCreatedAt()))
                .toList(), rows.size() > size);
    }

    @Override
    public AiProblemGenerationVO get(String generationId) {
        return detail(generationId, false);
    }

    @Override
    public AiProblemGenerationVO reviewDetail(String generationId) {
        return detail(generationId, true);
    }

    private AiProblemGenerationVO detail(String generationId, boolean reviewPage) {
        var caller = userService.requireCurrentUser();
        if (caller.role() != com.example.pojo.enums.UserRole.TEACHER) throw new BusinessException(403, "Teacher role required");
        AiProblemGenerationEntity entity = require(generationId);
        Long userId = caller.userId();
        if (!userId.equals(entity.getUserId())) throw new BusinessException(404, "AI problem generation task not found");
        AiProblemGenerationVO view = new AiProblemGenerationVO();
        view.setGenerationId(entity.getId()); view.setStatus(status(entity.getStatus())); view.setStage(entity.getStage());
        view.setExecution(tasks.execution(entity.getId()));
        view.setStages(tasks.problemStages(entity.getId()));
        boolean retryable = view.getStatus() == AiProblemGenerationStatus.UNCERTAIN
                || (view.getStatus() == AiProblemGenerationStatus.FAILED && AiTaskStore.retryableProblemError(entity.getErrorMessage()));
        view.setRetryable(retryable);
        if (entity.getTargetLanguages() != null) {
            view.setTargetLanguages(List.of(entity.getTargetLanguages().split(",")));
            view.setReferenceLanguages(referenceLanguages(entity));
        }
        view.setTopicHint(entity.getTopicHint()); view.setDifficulty(entity.getDifficulty()); view.setRequestedTestCount(entity.getRequestedTestCount());
        view.setProblemKey(entity.getProblemKey()); view.setProblemId(entity.getProblemId());
        view.setVersion(entity.getCandidateVersion());
        boolean postApproval = reviewPage && switch (view.getStatus()) {
            case QUEUED, GENERATING, VALIDATING, FAILED, UNCERTAIN, EXPIRED -> true;
            default -> false;
        };
        if (postApproval) {
            var snapshot = tasks.approvedPreview(generationId);
            // Earlier tasks retained just the latest package. A test dispatch requires teacher approval.
            if (snapshot == null && entity.getPackageJson() != null) {
                boolean signed = sha256("approved:" + sha256(entity.getPackageJson())).equals(entity.getCandidateVersion());
                if (signed || (view.getExecution() != null && view.getExecution().generationCalls() >= 2)) {
                    snapshot = buildPreview(entity, true);
                    if (snapshot != null) snapshot.setApprovedDraft(signed);
                }
            }
            view.setPreview(snapshot);
        } else {
            view.setPreview(buildPreview(entity, reviewPage));
        }
        if (retryable) {
            boolean testsOnly = approvedForTestRetry(entity, view.getExecution()) != null;
            view.setRetryFromTests(testsOnly);
            if (!testsOnly) view.setResumeCandidateCount(tasks.resumeCandidateCount(entity.getId()));
        }
        view.setValidationSummary(validationSummary(entity));
        // Keep the legacy field as a bounded, human-readable summary.  The raw
        // package remains server-side only and is never serialized to the client.
        view.setValidationReport(validationSummary(entity));
        view.setErrorMessage(entity.getErrorMessage()); view.setCreatedAt(entity.getCreatedAt()); view.setStartedAt(entity.getStartedAt()); view.setFinishedAt(entity.getFinishedAt());
        return view;
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public CreateAiProblemGenerationVO retry(String generationId, com.example.pojo.dto.RetryAiTaskDTO request, String key) {
        var caller = userService.requireCurrentUser();
        if (caller.role() != com.example.pojo.enums.UserRole.TEACHER) throw new BusinessException(403, "Teacher role required");
        tasks.lockAdmission();
        AiProblemGenerationEntity original = require(generationId);
        if (!caller.userId().equals(original.getUserId())) throw new BusinessException(404, "AI problem generation task not found");
        String existing = tasks.existingRetry(generationId, request, key);
        if (existing != null) {
            var entity = require(existing);
            return new CreateAiProblemGenerationVO(entity.getId(), status(entity.getStatus()), entity.getRequestedTestCount(), entity.getCreatedAt());
        }
        var approved = approvedForTestRetry(original, tasks.execution(generationId));
        var next = enqueue(request(original), null, true);
        if (approved != null) {
            String child = next.getGenerationId();
            int copied = generationMapper.update(null, Wrappers.<AiProblemGenerationEntity>lambdaUpdate()
                    .eq(AiProblemGenerationEntity::getId, child)
                    .eq(AiProblemGenerationEntity::getUserId, caller.userId())
                    .eq(AiProblemGenerationEntity::getRequestHash, original.getRequestHash())
                    .eq(AiProblemGenerationEntity::getStatus, "QUEUED")
                    .isNull(AiProblemGenerationEntity::getPackageJson)
                    .set(AiProblemGenerationEntity::getPackageJson, approved.json())
                    .set(AiProblemGenerationEntity::getCandidateVersion, sha256("approved:" + sha256(approved.json()))));
            if (copied != 1) throw new BusinessException(409, "Approved task identity changed");
            tasks.saveApprovedPreview(child, approved.preview());
            tasks.saveApprovedPackage(child, approved.json());
        }
        tasks.linkRetry(generationId, next.getGenerationId(), key, request.getReason());
        return next;
    }

    private record ApprovedRetry(String json, AiProblemGenerationPreviewVO preview) {}

    private ApprovedRetry approvedForTestRetry(AiProblemGenerationEntity task,
                                               com.example.pojo.vo.AiTaskExecutionVO execution) {
        String error = task.getErrorMessage();
        if (!"GENERATOR_INVALID".equals(error) && !"GENERATOR_DUPLICATE".equals(error)) return null;
        var preview = tasks.approvedPreview(task.getId());
        if (preview == null || !preview.isApprovedDraft()) return null;
        String original = tasks.approvedPackage(task.getId());
        if (original != null) return new ApprovedRetry(original, preview);

        // Older approvals stored just the preview. The first test dispatch only added a
        // plan; a repair could also have changed private programs, so never infer it then.
        if (execution == null || execution.repairCalls() != 0 || execution.generationCalls() != 2
                || task.getPackageJson() == null) return null;
        var current = buildPreview(task, true);
        if (current == null) return null;
        current.setApprovedDraft(true);
        if (!objectMapper.valueToTree(current).equals(objectMapper.valueToTree(preview))) return null;
        var saved = (ObjectNode) objectMapper.readTree(task.getPackageJson());
        if (!saved.path("review").path("pendingSandbox").asBoolean(false)
                || !saved.path("generatorPlan").isObject() || !saved.path("validator").isObject()
                || !saved.path("inputSpec").isObject() || !saved.path("solutions").isArray()) return null;
        saved.remove("generatorPlan");
        saved.putArray("testCases");
        return new ApprovedRetry(objectMapper.writeValueAsString(saved), preview);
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
    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public CreateAiProblemGenerationVO approveDraft(String generationId, String version) {
        var caller = userService.requireCurrentUser();
        if (caller.role() != com.example.pojo.enums.UserRole.TEACHER) throw new BusinessException(403, "Teacher role required");
        tasks.lockAdmission();
        var entity = require(generationId);
        if (!caller.userId().equals(entity.getUserId())) throw new BusinessException(404, "Task not found");
        if (!"DRAFT_REVIEW".equals(entity.getStatus()) || version == null || entity.getPackageJson() == null
                || !version.equals(entity.getCandidateVersion()) || !version.equals(sha256(entity.getPackageJson()))) {
            throw new BusinessException(409, "Draft no longer available or version changed");
        }
        if (generationMapper.selectCount(Wrappers.<AiProblemGenerationEntity>lambdaQuery()
                .eq(AiProblemGenerationEntity::getUserId, caller.userId()).in(AiProblemGenerationEntity::getStatus, ACTIVE)) > 0) {
            throw new BusinessException(409, "Another task is running");
        }
        int changed = generationMapper.update(null, Wrappers.<AiProblemGenerationEntity>lambdaUpdate()
                .eq(AiProblemGenerationEntity::getId, generationId)
                .eq(AiProblemGenerationEntity::getUserId, caller.userId())
                .eq(AiProblemGenerationEntity::getStatus, "DRAFT_REVIEW")
                .eq(AiProblemGenerationEntity::getCandidateVersion, version)
                .set(AiProblemGenerationEntity::getStatus, "QUEUED")
                .set(AiProblemGenerationEntity::getStage, "WAITING_DISPATCH")
                .set(AiProblemGenerationEntity::getCandidateVersion, sha256("approved:" + version))
                .set(AiProblemGenerationEntity::getFinishedAt, null));
        if (changed != 1) throw new BusinessException(409, "Draft has already been handled");
        var snapshot = buildPreview(entity, true);
        if (snapshot == null) throw new BusinessException(409, "Draft preview unavailable");
        snapshot.setApprovedDraft(true);
        tasks.saveApprovedPreview(generationId, snapshot);
        tasks.saveApprovedPackage(generationId, entity.getPackageJson());
        tasks.resumeApprovedDraft(generationId);
        return new CreateAiProblemGenerationVO(generationId, AiProblemGenerationStatus.QUEUED,
                entity.getRequestedTestCount(), entity.getCreatedAt());
    }

    private void reviewDraft(WorkerClaim claim, AiProblemGenerationAgentClient.GeneratedPackage draft) {
        if (!draft.testCases().isEmpty() || draft.generatorPlan() != null) {
            throw new BusinessException(422, "Unexpected tests before teacher approval");
        }
        transition(claim, AiProblemGenerationStatus.VALIDATING, "CHECK_PUBLIC_SAMPLES");
        AiProblemGenerationAgentClient.GeneratedPackage verified;
        try (var checks = new QualityChecks(tasks, claim.task(), 1)) {
            checks.start(QualityChecks.Step.DRAFT_WAIT, 1);
            verified = sandboxSlots.call(() -> {
                checks.advance();
                checks.finish();
                return DraftSamples.verify(draft, sandbox, claim.generationId(),
                        claim.fencingToken(), () -> assertLease(claim),
                        () -> transition(claim, AiProblemGenerationStatus.VALIDATING, "RECHECK_PUBLIC_SAMPLES"), checks);
            });
        } catch (BusinessException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new BusinessException(503, "Public sample sandbox unavailable");
        }
        String json = objectMapper.writeValueAsString(verified);
        var update = workerWhere(claim).eq(AiProblemGenerationEntity::getStatus, "VALIDATING")
                .set(AiProblemGenerationEntity::getPackageJson, json)
                .set(AiProblemGenerationEntity::getCandidateVersion, sha256(json))
                .set(AiProblemGenerationEntity::getStatus, "DRAFT_REVIEW")
                .set(AiProblemGenerationEntity::getStage, "DRAFT_REVIEW")
                .set(AiProblemGenerationEntity::getFinishedAt, LocalDateTime.now());
        tasks.finish(claim.task(), () -> requireWorkerUpdate(update));
    }

    private List<String> referenceLanguages(AiProblemGenerationEntity entity) {
        var selected = List.of(entity.getTargetLanguages().split(","));
        // Keep already reviewed multi-language drafts compatible with their original Agent contract.
        if (entity.getPackageJson() != null && !entity.getPackageJson().isBlank()) {
            var saved = objectMapper.readTree(entity.getPackageJson()).path("problem").path("supportedLanguages");
            if (saved.isArray() && saved.size() > 1) return selected;
        }
        return List.of(LANGUAGE_PRIORITY.stream().filter(selected::contains).findFirst().orElseThrow());
    }

    public void execute(AiTaskClaim task) {
        String generationId = task.generationId();
        WorkerClaim claim = new WorkerClaim(task, require(generationId));
        AiProblemGenerationEntity entity = claim.entity();
        CreateAiProblemGenerationDTO request = request(entity);
        // Only request code for the reference language. The task retains all submission languages.
        request.setTargetLanguages(referenceLanguages(entity));
        if (entity.getPackageJson() == null) {
            transition(claim, AiProblemGenerationStatus.GENERATING, "GENERATE");
            reviewDraft(claim, tasks.model(task, "GENERATE", () -> agentClient.draft(request)));
            return;
        }
        String approved = entity.getPackageJson();
        if (!sha256("approved:" + sha256(approved)).equals(entity.getCandidateVersion())) {
            throw new BusinessException(409, "Teacher approval required for this draft");
        }
        transition(claim, AiProblemGenerationStatus.GENERATING, "GENERATE_TESTS");
        var execution = tasks.execution(generationId);
        String previousFailure = execution != null && execution.parentGenerationId() != null
                ? tasks.generatorRetryCause(generationId) : null;
        AiProblemGenerationAgentClient.GeneratedPackage pack = tasks.model(task, "GENERATE_TESTS",
                () -> previousFailure == null ? agentClient.generateTests(request, approved)
                        : agentClient.generateTests(request, approved, previousFailure));
        if (execution != null && execution.parentGenerationId() != null) {
            // An uncertain predecessor may already own an archived or partial draft.
            // Repeated model output must not reuse that predecessor's materialization key.
            pack = withRetryProblemKey(pack, generationId, 0);
        }
        ProblemAdminVO problem;
        int deterministicRepairRounds = 0;
        while (true) {
            assertLease(claim);
            updateGeneratedPackage(claim, pack);
            assertLease(claim);
            try (var checks = new QualityChecks(tasks, task, deterministicRepairRounds + 1)) {
                problem = materialize(pack, request, claim, checks);
                break;
            } catch (BusinessException ex) {
                DeterministicRepairInstruction instruction = deterministicRepairInstruction(ex);
                if (instruction == null) throw ex;
                tasks.invalidateTargets(task, instruction.repairTargets());
                if (deterministicRepairRounds >= MAX_DETERMINISTIC_REPAIR_ROUNDS || tasks.repairLimitReached(deterministicRepairRounds)) {
                    throw ex;
                }
                deterministicRepairRounds++;
                transition(claim, AiProblemGenerationStatus.GENERATING, "DETERMINISTIC_REPAIR");
                assertLease(claim);
                log.info("Requesting bounded deterministic repair {} for AI generation {} ({})",
                        deterministicRepairRounds, generationId, instruction.code());
                var previousPackage = pack;
                pack = tasks.model(task, "DETERMINISTIC_REPAIR", () -> ex instanceof ReferenceFailure.CrossCheck check
                        ? agentClient.repairReference(request, previousPackage, check.target)
                        : agentClient.repair(
                        request,
                        previousPackage,
                        instruction.issues(),
                        instruction.repairGuidance(),
                        instruction.repairTargets()
                ));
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
    }

    private ProblemAdminVO materialize(AiProblemGenerationAgentClient.GeneratedPackage pack,
            CreateAiProblemGenerationDTO request, WorkerClaim claim, QualityChecks checks) {
        List<String> inputs;
        boolean rescaled;
        transition(claim, AiProblemGenerationStatus.VALIDATING, "GENERATE_INPUTS");
        checks.start(QualityChecks.Step.GENERATE_INPUTS, pack.generatorPlan() == null
                ? pack.testCases().size() : pack.generatorPlan().cases().size());
        if (pack.generatorPlan() != null) {
            var generated = ProblemGenerator.generateChecked(sandbox, sandboxSlots,
                    new SandboxExecutionService.ExecutionAttempt("problem-generator-" + claim.generationId(),
                            null, String.valueOf(claim.fencingToken())),
                    pack.generatorPlan(), pack.inputSpec(), request.getSeed(),
                    pack.samples().stream().map(AiProblemGenerationAgentClient.GeneratedSample::inputData).toList(),
                    () -> assertLease(claim), checks::advance);
            inputs = generated.inputs();
            rescaled = generated.rescaled();
        } else {
            rescaled = false;
            inputs = pack.testCases().stream().map(item -> {
                String value = CaseFiles.store(item.inputData(), CaseFiles.INPUT);
                checks.advance();
                return value;
            }).toList();
        }
        checks.finish();
        transition(claim, AiProblemGenerationStatus.VALIDATING, "MATERIALIZE");
        checks.start(QualityChecks.Step.MATERIALIZE, 1);
        SaveProblemDTO problemRequest = new SaveProblemDTO();
        var problem = pack.problem();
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
        problemRequest.setSupportedLanguages(java.util.Arrays.stream(claim.entity().getTargetLanguages().split(","))
                .map(Language::valueOf).toList());
        ProblemAdminVO created = null;
        try {
            assertLease(claim);
            created = tasks.write(claim.task(), () -> problemService.createProblemDraft(problemRequest));
            String createdKey = created.getId();
            assertLease(claim);
            List<com.example.pojo.vo.ProblemSampleVO> samples = pack.samples().stream().map(sample -> {
                com.example.pojo.vo.ProblemSampleVO view = new com.example.pojo.vo.ProblemSampleVO();
                view.setInputData(sample.inputData());
                view.setOutputData(sample.outputData());
                return view;
            }).toList();
            tasks.write(claim.task(), () -> { problemService.addSampleCases(createdKey, samples); });
            assertLease(claim);
            ProblemMetadataDTO metadata = new ProblemMetadataDTO();
            metadata.setDifficulty(request.getDifficulty());
            metadata.setTagCodes(request.getTagCodes());
            tasks.write(claim.task(), () -> { metadataService.updateMetadata(createdKey, metadata); });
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
            tasks.write(claim.task(), () -> { solutionService.save(createdKey, primaryRequest); });
            assertLease(claim);
            if (!problemService.hasActiveReferenceSolution(entity.getId())) {
                throw new BusinessException(422, "Reference solution was not activated");
            }
            checks.advance();
            checks.finish();
            // Validate every model-generated input with an executable C++17 validator before
            // any hidden test case is persisted. InputSpec is useful but cannot express all
            // semantic rules, so the validator is the authoritative XCPC-style legality gate.
            transition(claim, AiProblemGenerationStatus.VALIDATING, "INPUT_VALIDATION");
            checks.start(QualityChecks.Step.INPUT_VALIDATION, pack.samples().size() + inputs.size());
            validateWithExecutableValidator(entity, pack.validator(), pack.samples(), inputs, problemRequest.getTimeLimitMs(), problemRequest.getMemoryLimitMb(), claim, checks);
            checks.finish();
            assertLease(claim);
            // Generate official expected outputs through the active reference solution.
            transition(claim, AiProblemGenerationStatus.VALIDATING, "TEST_DATA_CHECK");
            checks.start(QualityChecks.Step.TEST_DATA_CHECK, inputs.size());
            for (String input : inputs) {
                assertLease(claim);
                SaveProblemTestCaseDTO testRequest = new SaveProblemTestCaseDTO();
                testRequest.setInputData(CaseFiles.read(input));
                tasks.write(claim.task(), () -> { testCaseService.create(createdKey, testRequest); });
                checks.advance();
            }
            checks.finish();
            // Re-save every remaining solution after hidden cases exist. This is the authoritative
            // cross-language/differential agreement gate.
            transition(claim, AiProblemGenerationStatus.VALIDATING, "DIFFERENTIAL_CHECK");
            checks.start(QualityChecks.Step.DIFFERENTIAL_CHECK, solutions.size() - 1);
            for (int i = 1; i < solutions.size(); i++) {
                assertLease(claim);
                SaveProblemSolutionDTO solutionRequest = new SaveProblemSolutionDTO();
                solutionRequest.setLanguage(Language.valueOf(solutions.get(i).language()));
                solutionRequest.setSourceCode(solutions.get(i).sourceCode());
                try {
                    tasks.write(claim.task(), () -> { solutionService.save(createdKey, solutionRequest); });
                } catch (ReferenceFailure failure) {
                    var target = failure.target(solutions.get(i));
                    checks.referenceFailed(target);
                    throw new ReferenceFailure.CrossCheck(failure, target);
                }
                checks.advance();
            }
            checks.finish();
            // Deterministic checks are complete. Only the teacher decides whether to publish.
            assertLease(claim);
            if (pack.review() != null && pack.review().path("pendingSandbox").asBoolean(false)) {
                var report = objectMapper.createObjectNode()
                        .put("validatorPassed", true).put("differentialPassed", true)
                        .put("cases", inputs.size()).put("rescaled", rescaled);
                updateGeneratedPackage(claim, pack.withReview(report));
            }
            return problemService.getProblemForManagement(created.getId());
        } catch (Exception ex) {
            if (created != null && created.getId() != null) {
                try {
                    String createdKey = created.getId();
                    tasks.write(claim.task(), () -> { problemService.archiveProblem(createdKey); });
                } catch (Exception ignored) { }
            }
            throw ex;
        }
    }

    private void validateWithExecutableValidator(
            ProblemEntity problem,
            AiProblemGenerationAgentClient.GeneratedValidator validator,
            List<AiProblemGenerationAgentClient.GeneratedSample> samples,
            List<String> testCases,
            long timeLimitMs,
            long memoryLimitMb,
            WorkerClaim claim, QualityChecks checks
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
                int sampleCount = inputs.size();
                inputs.addAll(testCases);
                for (int index = 0; index < inputs.size(); index++) {
                    assertLease(claim);
                    SandboxExecutionService.RunResult run = sandbox.run(
                            attempt,
                            compilation.program(),
                            index < sampleCount ? inputs.get(index) : CaseFiles.read(inputs.get(index)),
                            Math.min(Math.max(100, timeLimitMs), 3000),
                            Math.min(Math.max(16, memoryLimitMb), 512)
                    );
                    if (!run.trustedMetrics() || run.timedOut() || run.memoryExceeded()
                            || run.outputExceeded() || run.exitCode() != 0) {
                        throw new BusinessException(422,
                                "Generated input validator rejected case " + index);
                    }
                    checks.advance();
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
        if (failure instanceof ReferenceFailure.CrossCheck check) {
            if (check.getCode() != 422) return null;
            return new DeterministicRepairInstruction(check.target.rule(), List.of(), "", List.of("SOLUTIONS"));
        }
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
                pack.meta(), pack.generatorPlan()
        );
    }

    private void normalize(CreateAiProblemGenerationDTO request, boolean retry) {
        if (request == null) throw new BusinessException(400, "request body is required");
        var tags = tagCatalog.resolveActive(request.getTagCodes()).stream()
                .sorted(Comparator.comparing(KnowledgeTagEntity::getCode)).toList();
        request.setTagCodes(tags.stream().map(KnowledgeTagEntity::getCode).toList());
        String topic = request.getTopicHint() == null ? "" : request.getTopicHint().strip();
        // A retry already carries the original prompt, including the names at admission.
        if (!retry && !tags.isEmpty()) {
            String names = String.join("、", tags.stream().map(KnowledgeTagEntity::getDisplayName).toList());
            topic = "请设计一道需要综合运用以下知识点的题目：" + names + "。" + (topic.isEmpty() ? "" : "\n" + topic);
        }
        if (topic.isBlank()) throw new BusinessException(400, "请选择知识点或填写题目方向");
        if (topic.length() > MAX_TOPIC_LENGTH) throw new BusinessException(400, "知识点和题目方向合计过长，请精简后重试");
        request.setTopicHint(topic);
        String difficulty = request.getDifficulty() == null ? "MEDIUM" : request.getDifficulty().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("EASY", "MEDIUM", "HARD").contains(difficulty)) throw new BusinessException(400, "difficulty is invalid");
        request.setDifficulty(difficulty);
        List<String> languages = request.getTargetLanguages() == null || request.getTargetLanguages().isEmpty() ? LANGUAGE_PRIORITY : request.getTargetLanguages();
        LinkedHashSet<String> normalized = new LinkedHashSet<>(); for (String value : languages) { if (value == null) throw new BusinessException(400, "targetLanguages contains null"); normalized.add(value.trim().toUpperCase(Locale.ROOT)); }
        if (normalized.stream().anyMatch(value -> !AiProblemGenerationAgentClient.LANGUAGES.contains(value))) throw new BusinessException(400, "targetLanguages contains unsupported language");
        request.setTargetLanguages(new ArrayList<>(normalized));
        if (request.getTestCaseCount() == null) request.setTestCaseCount(10);
        if (request.getTestCaseCount() < MIN_TESTS || request.getTestCaseCount() > Math.min(MAX_TESTS, Math.max(MIN_TESTS, properties.getMaxCaseCount()))) throw new BusinessException(400, "testCaseCount must be between 8 and configured maximum");
        String requirements = request.getAdditionalRequirements() == null ? "" : request.getAdditionalRequirements().trim();
        if (requirements.length() > MAX_REQUIREMENTS_LENGTH) throw new BusinessException(400, "additionalRequirements is too long");
        request.setAdditionalRequirements(requirements);
    }

    private CreateAiProblemGenerationDTO request(AiProblemGenerationEntity entity) {
        CreateAiProblemGenerationDTO request = new CreateAiProblemGenerationDTO();
        request.setTopicHint(entity.getTopicHint());
        request.setTagCodes(entity.getTagCodes() == null ? List.of() : List.of(entity.getTagCodes().split(",")));
        request.setDifficulty(entity.getDifficulty());
        request.setTargetLanguages(List.of(entity.getTargetLanguages().split(",")));
        request.setTestCaseCount(entity.getRequestedTestCount());
        request.setAdditionalRequirements(entity.getAdditionalRequirements());
        request.setSeed(entity.getSeedValue());
        return request;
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
    private AiProblemGenerationPreviewVO buildPreview(AiProblemGenerationEntity entity, boolean reviewPage) {
        AiProblemGenerationStatus current = status(entity.getStatus());
        if (!reviewPage && current != AiProblemGenerationStatus.DRAFT_REVIEW &&
                current != AiProblemGenerationStatus.REVIEW_REQUIRED && current != AiProblemGenerationStatus.PUBLISHED) {
            return null;
        }
        if (entity.getPackageJson() == null || entity.getPackageJson().isBlank()) return null;
        try {
            JsonNode root = objectMapper.readTree(entity.getPackageJson());
            JsonNode problem = root.path("problem");
            if (!problem.isObject()) return null;
            AiProblemGenerationPreviewVO preview = new AiProblemGenerationPreviewVO();
            if (problem.path("timeLimitMs").isInt()) preview.setTimeLimitMs(problem.path("timeLimitMs").asInt());
            if (problem.path("memoryLimitMb").isInt()) preview.setMemoryLimitMb(problem.path("memoryLimitMb").asInt());
            if (reviewPage && current == AiProblemGenerationStatus.REVIEW_REQUIRED) {
                preview.setCasePurposes(casePurposes(entity, root));
            }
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
            if (current == AiProblemGenerationStatus.DRAFT_REVIEW || reviewPage) {
                preview.setAlgorithm(root.path("solutionPlan").path("algorithm").asText(""));
                preview.setProof(root.path("solutionPlan").path("proof").asText(""));
                var refs = new ArrayList<AiProblemGenerationPreviewVO.Reference>();
                for (var solution : root.path("solutions")) {
                    if ("PRIMARY".equals(solution.path("role").asText())) {
                        refs.add(new AiProblemGenerationPreviewVO.Reference(solution.path("language").asText(),
                                solution.path("sourceCode").asText()));
                    }
                }
                preview.setReferences(refs);
            }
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

    private List<AiProblemGenerationPreviewVO.CasePurpose> casePurposes(AiProblemGenerationEntity task, JsonNode root) {
        JsonNode plan = root.path("generatorPlan").path("cases");
        if (!plan.isArray()) plan = root.path("testCases");
        if (!plan.isArray() || plan.isEmpty() || task.getProblemId() == null) return List.of();
        // Materialization appends one hidden case per descriptor, after the public samples.
        // Bind the mapping to the same ordered snapshot used for publication.
        var cases = new ArrayList<>(problemService.listTestCases(task.getProblemId()));
        var hidden = cases.stream().filter(c -> Boolean.FALSE.equals(c.getSample()))
                .sorted(Comparator.comparing(TestCaseEntity::getCaseIndex)).toList();
        if (hidden.size() != plan.size()) return List.of();
        var problem = problemService.getProblemEntityIncludingArchived(task.getProblemKey());
        if (!task.getProblemId().equals(problem.getId()) ||
                !materializedCandidateVersion(task, task.getProblemKey(), problem, problem.getPublicationStatus(), cases)
                        .equals(task.getCandidateVersion())) return List.of();
        var purposes = new ArrayList<AiProblemGenerationPreviewVO.CasePurpose>();
        for (int i = 0; i < hidden.size(); i++) {
            var descriptor = plan.get(i);
            purposes.add(new AiProblemGenerationPreviewVO.CasePurpose(hidden.get(i).getCaseIndex(),
                    descriptor.path("category").asText(""), descriptor.path("rationale").asText("")));
        }
        return purposes;
    }

    private String validationSummary(AiProblemGenerationEntity entity) {
        var current = status(entity.getStatus());
        if (current != AiProblemGenerationStatus.REVIEW_REQUIRED && current != AiProblemGenerationStatus.PUBLISHED)
            return "自动检查尚未通过";
        String packageJson = entity.getPackageJson();
        if (packageJson == null || packageJson.isBlank()) return "尚未完成自动检查";
        try {
            JsonNode root = objectMapper.readTree(packageJson);
            int samples = root.path("problem").path("samples").isArray()
                    ? root.path("problem").path("samples").size() : 0;
            int tests = root.path("generatorPlan").path("cases").isArray()
                    ? root.path("generatorPlan").path("cases").size() : root.path("testCases").size();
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
        return materializedCandidateVersion(generation, problemKey, problem, problem.getPublicationStatus());
    }

    /** Only the teacher-published package whose complete reviewed materialization still matches can validate coach inputs. */
    @Override
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public String approvedInputValidator(Long problemId, String problemKey) {
        var generations = generationMapper.selectList(Wrappers.<AiProblemGenerationEntity>lambdaQuery()
                .eq(AiProblemGenerationEntity::getProblemId, problemId).eq(AiProblemGenerationEntity::getProblemKey, problemKey)
                .eq(AiProblemGenerationEntity::getStatus, "PUBLISHED").isNotNull(AiProblemGenerationEntity::getPublishedBy)
                .isNotNull(AiProblemGenerationEntity::getPublishedAt).last("LIMIT 2"));
        if (generations.size() != 1) return null;
        var generation = generations.getFirst();
        var problem = problemService.getProblemEntityIncludingArchived(problemKey);
        // Publication changes only this field after checking the candidate digest in the same transaction.
        if (!problemId.equals(problem.getId()) || !"PUBLISHED".equals(problem.getPublicationStatus())
                || !materializedCandidateVersion(generation, problemKey, problem, "DRAFT").equals(generation.getCandidateVersion())) return null;
        var validator = objectMapper.readTree(generation.getPackageJson()).path("validator");
        String source = validator.path("sourceCode").asString("");
        return "CPP17".equals(validator.path("language").asString("")) && !source.isBlank() ? source : null;
    }

    private String materializedCandidateVersion(AiProblemGenerationEntity generation, String problemKey,
                                                 ProblemEntity problem, String reviewedPublicationStatus) {
        return materializedCandidateVersion(generation, problemKey, problem, reviewedPublicationStatus,
                new ArrayList<>(problemService.listTestCases(problem.getId())));
    }

    private String materializedCandidateVersion(AiProblemGenerationEntity generation, String problemKey,
            ProblemEntity problem, String reviewedPublicationStatus, List<TestCaseEntity> cases) {
        StringBuilder value = new StringBuilder(4096);
        appendVersionPart(value, generation.getPackageJson());
        appendVersionPart(value, problem.getId());
        // The immutable candidate key also preserves fingerprints created before public numbering.
        String candidateKey = problem.getProblemKey();
        if (generation.getPackageJson() != null) {
            var candidate = objectMapper.readTree(generation.getPackageJson());
            if (candidate != null) candidateKey = candidate.path("problem").path("problemKey").asText(candidateKey);
        }
        appendVersionPart(value, candidateKey);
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
        appendVersionPart(value, reviewedPublicationStatus);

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

    private void transition(WorkerClaim claim, AiProblemGenerationStatus next, String stage) {
        LocalDateTime now = LocalDateTime.now();
        var update = workerWhere(claim)
                .in(AiProblemGenerationEntity::getStatus, WORKING)
                .set(AiProblemGenerationEntity::getStatus, next.name())
                .set(AiProblemGenerationEntity::getStage, stage);
        if (claim.entity().getStartedAt() == null) update.set(AiProblemGenerationEntity::getStartedAt, now);
        tasks.write(claim.task(), () -> { requireWorkerUpdate(update); });
        claim.entity().setStatus(next.name());
        claim.entity().setStage(stage);
        if (claim.entity().getStartedAt() == null) claim.entity().setStartedAt(now);
    }

    private void updateGeneratedPackage(WorkerClaim claim, AiProblemGenerationAgentClient.GeneratedPackage pack) {
        var update = workerWhere(claim)
                .in(AiProblemGenerationEntity::getStatus, WORKING)
                .set(AiProblemGenerationEntity::getPackageJson, toJson(pack))
                .set(AiProblemGenerationEntity::getCandidateVersion, null)
                .set(AiProblemGenerationEntity::getValidationReport, toJson(pack.review()))
                .set(AiProblemGenerationEntity::getStage, "GENERATE_RESULT");
        tasks.write(claim.task(), () -> { requireWorkerUpdate(update); });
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
        tasks.finish(claim.task(), () -> { requireWorkerUpdate(update); });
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

    private void assertLease(WorkerClaim claim) { tasks.assertLease(claim.task()); }

    private LambdaUpdateWrapper<AiProblemGenerationEntity> workerWhere(WorkerClaim claim) {
        return Wrappers.<AiProblemGenerationEntity>lambdaUpdate()
                .eq(AiProblemGenerationEntity::getId, claim.generationId());
    }

    private void requireWorkerUpdate(LambdaUpdateWrapper<AiProblemGenerationEntity> update) {
        if (generationMapper.update(null, update) != 1) throw new com.example.problem.ai.task.AiTaskStore.StaleClaimException();
    }

    private AiProblemGenerationStatus status(String value) { try { return AiProblemGenerationStatus.valueOf(value); } catch (Exception ex) { return AiProblemGenerationStatus.FAILED; } }
    private String normalizeIdempotencyKey(String value) { if (value == null || value.isBlank()) return null; String trimmed = value.trim(); if (trimmed.length() > 128) throw new BusinessException(400, "Idempotency-Key is too long"); return trimmed; }
    private String requestHash(CreateAiProblemGenerationDTO request) {
        String value = request.getTopicHint()+"|"+request.getDifficulty()+"|"+request.getTargetLanguages()
                +"|"+request.getTestCaseCount()+"|"+request.getAdditionalRequirements()+"|"+request.getSeed();
        if (!request.getTagCodes().isEmpty()) value += "|" + String.join(",", request.getTagCodes());
        return sha256(value);
    }
    private String toJson(Object value) { try { return objectMapper.writeValueAsString(value); } catch (JacksonException ex) { return "{}"; } }

    private record DeterministicRepairInstruction(
            String code,
            List<String> issues,
            String repairGuidance,
            List<String> repairTargets
    ) {
    }

    private record WorkerClaim(AiTaskClaim task, AiProblemGenerationEntity entity) {
        String generationId() { return task.generationId(); }
        long fencingToken() { return task.fencingToken(); }
    }

}
