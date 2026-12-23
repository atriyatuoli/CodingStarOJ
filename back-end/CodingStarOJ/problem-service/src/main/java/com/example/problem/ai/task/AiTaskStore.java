package com.example.problem.ai.task;

import cn.hutool.crypto.digest.DigestUtil;
import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.RetryAiTaskDTO;
import com.example.pojo.vo.AiTaskExecutionVO;
import com.example.pojo.vo.AiProblemGenerationPreviewVO;
import com.example.problem.ai.AiAgentCallException;
import com.example.problem.ai.AiInvocation;
import com.example.problem.ai.ProblemStage;
import com.example.problem.ai.ProblemCheckpoint;
import com.example.pojo.vo.AiProblemStageVO;
import tools.jackson.databind.ObjectMapper;
import com.example.problem.mapper.AiTaskMapper;
import com.example.problem.mapper.AiGenerationLogMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Durable execution handoff and Outbox share the same problem-owned journal row. */
@Service
public class AiTaskStore {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AiTaskStore.class);
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.micrometer.core.instrument.MeterRegistry meters;
    @org.springframework.beans.factory.annotation.Value("${RUNTIME_INSTANCE_ID:unmanaged}")
    private String instance = "unmanaged";
    private final AiTaskMapper tasks;
    private final AiGenerationLogMapper journal;
    private final AiGenerationProperties properties;
    private final AiTaskProperties dispatch;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;

    public AiTaskStore(AiTaskMapper tasks, AiGenerationLogMapper journal,
                       AiGenerationProperties properties, AiTaskProperties dispatch,
                       PlatformTransactionManager manager, ObjectMapper json) {
        this.json = json;
        this.tasks = tasks;
        this.journal = journal;
        this.properties = properties;
        this.dispatch = dispatch;
        transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public void lockAdmission() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("AI admission requires a local transaction");
        }
        if (tasks.lockAdmission() == null) throw new IllegalStateException("Missing AI admission lock");
    }

    public void accept(String id, String kind) {
        requireCapacity(id, kind);
        tasks.accept(id, kind, dispatch.getTotalBudgetMs() * 1000);
        log.info("ai.admission.staged task={} kind={} requestId={} instance={}", id, kind,
                com.example.common.http.ServiceHeaders.currentRequestId(), instance);
    }

    // Stored alongside the private artifacts, outside the APG: event stream and retry checkpoints.
    public void saveApprovedPreview(String id, AiProblemGenerationPreviewVO preview) {
        journal.saveArtifact(id, "DRAFT_PREVIEW_V1", json.writeValueAsString(preview));
    }

    /** Private approval snapshot. Never copied into client responses or model checkpoints. */
    public void saveApprovedPackage(String id, String approved) {
        journal.saveArtifact(id, "APPROVED_PACKAGE_V1", approved);
    }

    public String approvedPackage(String id) {
        return journal.approvedArtifact(id, "APPROVED_PACKAGE_V1");
    }

    public String generatorRetryCause(String id) {
        return tasks.retryCause(id);
    }

    public AiProblemGenerationPreviewVO approvedPreview(String id) {
        var payload = journal.approvedArtifact(id, "DRAFT_PREVIEW_V1");
        return payload == null ? null : json.readValue(payload, AiProblemGenerationPreviewVO.class);
    }

    public void resumeApprovedDraft(String id) {
        requireCapacity(id, "PROBLEM");
        int changed = tasks.resumeDraft(id, dispatch.getTotalBudgetMs() * 1000);
        if (changed != 1) throw new BusinessException(409, "Draft has already been handled");
    }

    private void requireCapacity(String id, String kind) {
        long pending = tasks.countPending();
        if (pending >= Math.max(1, properties.getMaxConcurrentJobs()) + Math.max(1, properties.getMaxQueuedJobs())) {
            throw new BusinessException(429, "AI task capacity is full; try again later");
        }
        requireKind(kind);
        long userId = tasks.generationUser(id, kind);
        long userPending = tasks.countPendingByUser(userId);
        if (userPending >= Math.max(1, properties.getMaxPendingJobsPerUser())) {
            throw new BusinessException(429, "Too many pending AI generation tasks");
        }
    }

    public String existingRetry(String id, RetryAiTaskDTO request, String key) {
        if (request == null || !Boolean.TRUE.equals(request.getConfirmPossibleCharge())) {
            throw new BusinessException(422, "Confirm that a new attempt may incur an additional model charge");
        }
        if (request.getReason() == null || request.getReason().isBlank() || request.getReason().length() > 200) {
            throw new BusinessException(422, "A retry reason between 1 and 200 characters is required");
        }
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,80}")) {
            throw new BusinessException(422, "A valid retry Idempotency-Key is required");
        }
        request.setReason(request.getReason().trim());
        var row = tasks.lockRetry(id);
        if (row == null || !("UNCERTAIN".equals(row.state())
                || ("FAILED".equals(row.state()) && "PROBLEM".equals(row.kind())
                    && retryableProblemError(row.lastError())))) {
            throw new BusinessException(409, "This AI attempt cannot be manually retried");
        }
        if (row.retryId() != null) {
            String childReason = tasks.retryReason(row.retryId());
            if (!retryKey(key).equals(row.retryKey()) || !request.getReason().equals(childReason)) {
                throw new BusinessException(409, "This attempt already has a different manual retry");
            }
            return row.retryId();
        }
        if (row.manualRetries() >= dispatch.getMaxManualRetries()) {
            throw new BusinessException(429, "AI manual retry budget exhausted");
        }
        return null;
    }

    public void linkRetry(String original, String next, String key, String reason) {
        var row = tasks.lockRetry(original);
        if (row == null) throw new IllegalStateException("Missing AI retry parent");
        tasks.linkParent(next, original, row.rootId() == null ? original : row.rootId(), row.manualRetries() + 1, reason);
        tasks.linkChild(original, next, retryKey(key));
        if (original.startsWith("apg_") && next.startsWith("apg_")) {
            // Copy only within the same authorized, immutable retry intent. No public payload is accepted.
            String saved = priorCheckpoint(original);
            if (saved == null) return;
            journal.copyCheckpoint(original, next, saved);
        }
    }

    private String priorCheckpoint(String id) {
        var row = journal.checkpoint(id);
        if (row == null) return null;
        try {
            // Legacy pre-review failures do not identify which sample, spec or program failed.
            // Replaying all seven artifacts would reproduce the same failure without a new draft.
            String code = row.lastError();
            if ("AI_TASK_FAILED".equals(code) || isDraftSampleFailure(code)) return null;
            var checkpoint = json.readTree(row.payload());
            if (checkpoint.path("artifacts") instanceof tools.jackson.databind.node.ObjectNode artifacts) {
                if ("GENERATOR_DUPLICATE".equals(code)) artifacts.remove("test_plan");
                if ("GENERATOR_INVALID".equals(code)) {
                    // The final input contract and generator can disagree. Recheck the original
                    // draft in the editor; downstream checkpoints still require matching inputs.
                    artifacts.remove("statement_samples");
                    artifacts.remove("test_plan");
                }
                if (isReferenceFailure(code)) {
                    artifacts.remove(code.contains("_PRIMARY_") ? "primary_solutions" : "independent_solutions");
                    artifacts.remove("test_plan");
                }
            }
            return ProblemCheckpoint.encode(json, checkpoint);
        } catch (tools.jackson.core.JacksonException corrupt) {
            return null;
        }
    }

    private static boolean isDraftSampleFailure(String code) {
        return java.util.Arrays.stream(com.example.problem.ai.DraftSamples.Failure.values())
                .anyMatch(reason -> reason.name().equals(code));
    }

    private static boolean isReferenceFailure(String code) {
        return code != null && code.matches("REF_(JAVA21|CPP17|C17|PYTHON3)_(PRIMARY|INDEPENDENT)_(BUILD|SAMPLE|HIDDEN)_(TIME|MEMORY|OUTPUT|RUNTIME|MISMATCH|COMPILE|UNAVAILABLE)");
    }

    public static boolean retryableProblemError(String code) {
        return "AI_TASK_FAILED".equals(code) || isReferenceFailure(code) || isDraftSampleFailure(code)
                || "GENERATOR_DUPLICATE".equals(code) || "GENERATOR_INVALID".equals(code)
                || (code != null && code.startsWith("AI:review:")
                && !code.endsWith(":PROVIDER_5XX"));
    }

    public boolean repairLimitReached(int used) {
        return used >= dispatch.getMaxRepairCalls();
    }

    /** Remove rejected results before sending another paid request. Downstream artifacts bind to their inputs. */
    public void invalidateTargets(AiTaskClaim claim, List<String> targets) {
        write(claim, () -> {
            lockClaim(claim);
            String id = claim.generationId();
            String prior = priorCheckpoint(id);
            if (prior == null) return;
            var node = json.readTree(prior);
            var artifacts = (tools.jackson.databind.node.ObjectNode) node.path("artifacts");
            for (String target : targets) {
                switch (target) {
                    case "DRAFT" -> { artifacts.remove("problem_draft"); artifacts.remove("statement_samples"); }
                    case "SOLUTION_PLAN" -> artifacts.remove("solution_plan");
                    case "CORRECTNESS_EVIDENCE" -> artifacts.remove("correctness_evidence");
                    case "VALIDATOR" -> artifacts.remove("validator");
                    case "SOLUTIONS" -> { artifacts.remove("primary_solutions"); artifacts.remove("independent_solutions"); }
                    case "TEST_CASES" -> artifacts.remove("test_plan");
                    default -> throw new IllegalArgumentException("Unknown repair target");
                }
            }
            journal.clearCheckpoint(id);
            String saved = ProblemCheckpoint.encode(json, node);
            if (saved != null) journal.saveArtifact(id, "RESUME_V1", saved);
        });
    }

    public int resumeCandidateCount(String id) {
        String saved = priorCheckpoint(id);
        return saved == null ? 0 : json.readTree(saved).path("artifacts").size();
    }

    private static String retryKey(String value) { return DigestUtil.sha256Hex(value); }

    public AiTaskExecutionVO execution(String id) {
        var row = tasks.execution(id);
        if (row == null) return null;
        return new AiTaskExecutionVO(row.root(), row.parent(), row.retry(), row.manualRetries(),
                dispatch.getMaxManualRetries(), row.dispatchAttempts(), row.attempts(), row.specCalls(),
                row.generationCalls(), row.repairCalls(), row.deadline(), Math.max(0L, row.remainingMs()),
                Math.max(0L, row.elapsedMs()), row.reason(), row.lastRequest());
    }

    public List<Delivery> dueDispatch() {
        return tasks.dueDispatch(dispatch.getBatchSize()).stream()
                .map(row -> new Delivery(row.id(), row.kind(), row.attempts())).toList();
    }

    public boolean claimDispatch(String id, String owner) {
        return tasks.claimDispatch(id, owner, dispatch.getPublishLeaseMs() * 1000) == 1;
    }

    public void dispatched(String id, String owner, String error, long retryMs) {
        tasks.dispatched(id, owner, error == null ? "SENT" : "PENDING", error, retryMs * 1000);
    }

    /** Called before ACK. A duplicate delivery cannot reset a running/terminal task. */
    public void receive(AiTaskMessage message) {
        transactions.executeWithoutResult(tx -> {
            var row = tasks.lockIdentity(message.generationId());
            if (row == null || !message.kind().equals(row.kind())) {
                throw new IllegalArgumentException("AI dispatch identity does not match a persisted task");
            }
            if (!"WAITING_DISPATCH".equals(row.state())) return;
            tasks.receive(message.generationId());
            progress(message.generationId(), message.kind(), "QUEUED", "QUEUED", null, false);
        });
    }

    public List<String> ready() {
        return tasks.ready(dispatch.getBatchSize());
    }

    public AiTaskClaim claim(String id) {
        return transactions.execute(tx -> {
            lockAdmission();
            if (tasks.countClaimed() >= Math.max(1, properties.getMaxConcurrentJobs())) return null;
            String owner = UUID.randomUUID().toString();
            if (tasks.claim(id, owner, dispatch.getLeaseMs() * 1000, dispatch.getMaxAttempts()) != 1) return null;
            AiTaskClaim claim = tasks.currentClaim(id);
            progress(id, claim.kind(), "GENERATING", "PREPARING", null, false);
            return claim;
        });
    }

    public boolean renew(AiTaskClaim claim) {
        return tasks.renew(claim, dispatch.getLeaseMs() * 1000) == 1;
    }

    public void assertLease(AiTaskClaim claim) {
        assertDeadline(claim);
        if (tasks.countClaims(claim) != 1) throw new StaleClaimException();
    }

    /** Fence at commit: external sandbox calls may run here without locking the lease row. */
    public <T> T write(AiTaskClaim claim, Supplier<T> action) {
        return transactions.execute(tx -> {
            assertLease(claim);
            T result = action.get();
            assertDeadline(claim);
            lockClaim(claim);
            return result;
        });
    }

    public void write(AiTaskClaim claim, Runnable action) { write(claim, () -> { action.run(); return null; }); }

    public void finish(AiTaskClaim claim, Runnable result) {
        transactions.executeWithoutResult(tx -> {
            assertLease(claim);
            result.run();
            assertDeadline(claim);
            lockClaim(claim);
            tasks.finish(claim.generationId());
        });
    }

    private record StoredStage(String requestId, int attempt, ProblemStage fact) {}

    // Local checks and Agent requests share a single append-only cursor. No model-call counters change.
    public void recordQuality(AiTaskClaim claim, ProblemStage fact) {
        if (!"PROBLEM".equals(claim.kind()) || fact.quality() == null) throw new IllegalArgumentException();
        write(claim, () -> {
            lockClaim(claim);
            journal.saveStage(claim.generationId(), "APG:" + fact.stage(),
                    json.writeValueAsString(new StoredStage("quality", claim.attempt(), fact)), fact.durationMs());
        });
    }

    private List<StoredStage> storedStages(String id) {
        return journal.stagePayloads(id).stream().map(row -> json.readValue(row, StoredStage.class)).toList();
    }

    public List<AiProblemStageVO> problemStages(String id) {
        var result = new java.util.ArrayList<AiProblemStageVO>();
        for (var row : storedStages(id)) result.add(row.fact().view(result.size() + 1, row.attempt()));
        return result;
    }

    public record ProblemState(String status, String stage, int eventCount) {}

    public ProblemState ownedProblemStatus(String id, long owner) {
        var row = journal.ownedStatus(id, owner);
        return row == null ? null : new ProblemState(row.status(), row.stage(), row.eventCount());
    }

    // Live and final snapshots share one ordered prefix per paid request.
    private void recordStages(AiTaskClaim claim, String requestId, List<ProblemStage> stages, String checkpoint) {
        if (stages.isEmpty() || !"PROBLEM".equals(claim.kind())) return;
        lockClaim(claim);
        String id = claim.generationId();
        String current = tasks.lastRequest(id);
        if (!requestId.equals(current)) throw new StaleClaimException();
        var prefix = storedStages(id).stream().filter(row -> requestId.equals(row.requestId()))
                .map(StoredStage::fact).toList();
        if (stages.size() < prefix.size() || !prefix.equals(stages.subList(0, prefix.size()))) return;
        if (checkpoint != null) {
            journal.clearCheckpoint(id);
            journal.saveArtifact(id, "RESUME_V1", checkpoint);
        }
        for (var fact : stages.subList(prefix.size(), stages.size())) {
            journal.saveStage(id, "APG:" + fact.stage(),
                    json.writeValueAsString(new StoredStage(requestId, claim.attempt(), fact)), fact.durationMs());
        }
    }

    /** Persist the paid-call boundary before sending; no timeout permits automatic replay. */
    public <T> T model(AiTaskClaim claim, String stage, Supplier<T> request) {
        boolean review = "SEMANTIC_REVIEW".equals(stage);
        if (review && !"PROBLEM".equals(claim.kind())) throw new IllegalArgumentException("Invalid review task");
        boolean tests = "GENERATE_TESTS".equals(stage);
        if (tests && !"PROBLEM".equals(claim.kind())) throw new IllegalArgumentException("Invalid test task");
        boolean repair = "DETERMINISTIC_REPAIR".equals(stage);
        String requestId = UUID.randomUUID().toString();
        var checkpoint = "PROBLEM".equals(claim.kind()) && "GENERATE".equals(stage)
                ? new ProblemCheckpoint(priorCheckpoint(claim.generationId())) : null;
        boolean previous = write(claim, () -> {
            lockClaim(claim);
            var calls = tasks.calls(claim.generationId());
            int used = switch (stage) {
                case "SPEC" -> calls.spec();
                case "DETERMINISTIC_REPAIR" -> calls.repair();
                case "GENERATE", "GENERATE_TESTS", "SEMANTIC_REVIEW" -> calls.generation();
                default -> throw new IllegalArgumentException("Unknown AI stage");
            };
            int maximum = repair ? dispatch.getMaxRepairCalls() : 1;
            if (tests) maximum = 2;
            // Draft, approved test plan, then one review per package.
            if (review) maximum = 3 + calls.repair();
            if (used >= maximum) throw new AiTaskBudgetExceededException("AI_STAGE_BUDGET_EXHAUSTED");
            tasks.beginCall(claim.generationId(), stage, requestId);
            return calls.started();
        });
        long started = System.nanoTime();
        String outcome = "UNKNOWN";
        var stages = new java.util.ArrayList<ProblemStage>();
        try {
            long remaining = remainingMs(claim.generationId());
            long duration = Math.min(remaining, Math.max(1, properties.getTimeoutSeconds()) * 1000L);
            if (repair) duration = Math.min(duration, dispatch.getRepairBudgetMs());
            var invocation = new AiInvocation(claim.generationId(), claim.attempt(), requestId,
                    System.currentTimeMillis() + duration, System.nanoTime() + duration * 1_000_000, stages,
                    (snapshot, data) -> write(claim, () -> recordStages(claim, requestId, snapshot,
                            checkpoint == null ? null : data)), checkpoint, dispatch.getMaxProblemModelCalls());
            T result = AiInvocation.call(invocation, request);
            write(claim, () -> {
                recordStages(claim, requestId, stages, checkpoint == null ? null : checkpoint.latest());
                tasks.finishCall(claim.generationId());
            });
            outcome = "RECEIVED";
            return result;
        } catch (AiAgentCallException failure) {
            outcome = failure.outcome().name();
            if (!stages.isEmpty()) write(claim, () -> recordStages(claim, requestId, stages,
                    checkpoint == null ? null : checkpoint.latest()));
            if (failure.outcome() == AiAgentCallException.Outcome.REVIEW_FAILED) {
                outcome = "REJECTED";
                write(claim, () -> tasks.finishCall(claim.generationId()));
            } else if (failure.outcome() != AiAgentCallException.Outcome.UNKNOWN) {
                write(claim, () -> tasks.cancelCall(claim.generationId(), stage, previous));
            }
            throw failure;
        } catch (StaleClaimException stale) { outcome = "STALE"; throw stale;
        } catch (RuntimeException failure) {
            outcome = "REJECTED";
            // A received response rejected by deterministic protocol validation is final, not a retry.
            write(claim, () -> tasks.finishCall(claim.generationId()));
            throw failure;
        } finally {
            long elapsed = System.nanoTime() - started;
            log.info("ai.stage task={} attempt={} aiRequest={} stage={} outcome={} instance={} requestId={} durationMs={}",
                    claim.generationId(), claim.attempt(), requestId, stage, outcome, instance,
                    com.example.common.http.ServiceHeaders.currentRequestId(), java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(elapsed));
            if (meters != null) meters.timer("codingstar.ai.stage.duration", "stage", stage, "outcome", outcome)
                    .record(elapsed, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    public void failed(AiTaskClaim claim, Exception failure) {
        // Locate the failing code path without persisting SQL, generated sources or provider text.
        var origin = java.util.Arrays.stream(failure.getStackTrace())
                .filter(frame -> frame.getClassName().startsWith("com.example.")).findFirst();
        log.warn("ai.task.failure task={} attempt={} type={} origin={} requestId={}",
                claim.generationId(), claim.attempt(), failure.getClass().getSimpleName(),
                origin.map(StackTraceElement::toString).orElse("external"),
                com.example.common.http.ServiceHeaders.currentRequestId());
        transactions.executeWithoutResult(tx -> {
            lockClaim(claim);
            var calls = tasks.calls(claim.generationId());
            boolean called = calls.started();
            boolean unknown = calls.inFlight();
            boolean capacity = failure instanceof AiAgentCallException call && call.outcome() == AiAgentCallException.Outcome.NOT_ACCEPTED;
            if (capacity && !called && claim.attempt() < dispatch.getMaxAttempts()) {
                tasks.waitForCapacity(claim.generationId(), dispatch.getRetryMs() * 1000);
                progress(claim.generationId(), claim.kind(), "QUEUED", "WAITING_RESOURCE", "AGENT_CAPACITY", false);
            } else {
                String budgetCode = failure instanceof AiTaskBudgetExceededException ? failure.getMessage()
                        : failure instanceof AiAgentCallException call && call.outcome() == AiAgentCallException.Outcome.EXPIRED
                        ? "DEADLINE_EXCEEDED" : null;
                String code = unknown ? "MODEL_RESULT_UNCERTAIN" : budgetCode != null ? budgetCode : capacity ? "CAPACITY_REJECTED" : "AI_TASK_FAILED";
                if (failure instanceof AiAgentCallException.ProblemFailure detail) code = detail.diagnostic();
                if (!unknown && failure instanceof com.example.problem.ai.DraftSamples.Rejected rejected)
                    code = rejected.getMessage();
                if (!unknown && failure instanceof com.example.problem.ai.ReferenceFailure.CrossCheck check)
                    code = check.target.rule();
                if (!unknown && failure instanceof com.example.problem.ai.ProblemGenerator.Rejected rejected)
                    code = rejected.getMessage();
                terminal(claim.generationId(), claim.kind(), unknown ? "UNCERTAIN" : "FAILED", code);
            }
        });
    }

    /** Only expired claims are touched. Any prior accepted call makes replay unsafe. */
    public void recoverExpired() {
        for (String id : tasks.expiredDeadlines(dispatch.getBatchSize())) {
            transactions.executeWithoutResult(tx -> {
                var row = tasks.lockDeadline(id);
                if (row == null) return;
                terminal(id, row.kind(), row.inFlight() ? "UNCERTAIN" : "FAILED",
                        row.inFlight() ? "MODEL_RESULT_UNCERTAIN" : "DEADLINE_EXCEEDED");
            });
        }
        for (String id : tasks.expiredLeases(dispatch.getBatchSize())) {
            transactions.executeWithoutResult(tx -> {
                var row = tasks.lockExpiredLease(id);
                if (row == null) return;
                String kind = row.kind();
                if (row.started()) {
                    terminal(id, kind, "UNCERTAIN", "MODEL_RESULT_UNCERTAIN");
                    recovered(id, "UNCERTAIN");
                } else if (row.attempts() >= dispatch.getMaxAttempts()) {
                    terminal(id, kind, "FAILED", "SAFE_RECOVERY_EXHAUSTED");
                    recovered(id, "EXHAUSTED");
                } else {
                    tasks.restoreReady(id);
                    progress(id, kind, "QUEUED", "QUEUED", null, false);
                    recovered(id, "READY");
                }
            });
        }
    }

    private void recovered(String id, String outcome) {
        TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
            @Override public void afterCommit() {
                log.info("ai.recovered task={} outcome={} instance={}", id, outcome, instance);
                if (meters != null) meters.counter("codingstar.ai.recoveries", "outcome", outcome).increment();
            }
        });
    }

    private long remainingMs(String id) {
        Long remaining = tasks.remainingMs(id);
        if (remaining == null || remaining <= 0) throw new AiTaskBudgetExceededException("DEADLINE_EXCEEDED");
        return remaining;
    }

    private void assertDeadline(AiTaskClaim claim) { remainingMs(claim.generationId()); }

    private void terminal(String id, String kind, String state, String code) {
        tasks.terminate(id, state, code);
        progress(id, kind, state, state, code, true);
    }

    private void progress(String id, String kind, String status, String stage, String error, boolean terminal) {
        requireKind(kind);
        int changed = tasks.progress(id, kind, status, stage, error, terminal);
        if (changed != 1) throw new IllegalStateException("Missing AI business task");
    }

    private static void requireKind(String kind) {
        if (!"INPUT".equals(kind) && !"PROBLEM".equals(kind)) throw new IllegalArgumentException("Unknown AI task kind");
    }

    private void lockClaim(AiTaskClaim claim) {
        if (tasks.lockClaim(claim) == null) {
            throw new StaleClaimException();
        }
    }

    public record Delivery(String id, String kind, int attempts) { }
    public static class StaleClaimException extends RuntimeException { }
}
