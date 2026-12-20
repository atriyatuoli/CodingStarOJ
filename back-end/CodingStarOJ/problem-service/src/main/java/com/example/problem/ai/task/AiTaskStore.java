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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Durable execution handoff and Outbox share the same problem-owned journal row. */
@Component
public class AiTaskStore {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AiTaskStore.class);
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.micrometer.core.instrument.MeterRegistry meters;
    @org.springframework.beans.factory.annotation.Value("${RUNTIME_INSTANCE_ID:unmanaged}")
    private String instance = "unmanaged";
    private final JdbcTemplate db;
    private final AiGenerationProperties properties;
    private final AiTaskProperties dispatch;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;

    public AiTaskStore(JdbcTemplate db, AiGenerationProperties properties, AiTaskProperties dispatch,
                       PlatformTransactionManager manager, ObjectMapper json) {
        this.json = json;
        this.db = db;
        this.properties = properties;
        this.dispatch = dispatch;
        transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public void lockAdmission() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("AI admission requires a local transaction");
        }
        db.queryForObject("SELECT id FROM oj_ai_task WHERE id='admission' FOR UPDATE", String.class);
    }

    public void accept(String id, String kind) {
        requireCapacity(id, kind);
        String table = businessTable(kind);
        db.update("INSERT INTO oj_ai_task(id,kind,state,user_id,root_id,deadline_at) "
                + "SELECT ?,?,'WAITING_DISPATCH',user_id,?,TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)) FROM "
                + table + " WHERE id=?", id, kind, id, dispatch.getTotalBudgetMs() * 1000, id);
        log.info("ai.admission.staged task={} kind={} requestId={} instance={}", id, kind,
                com.example.common.http.ServiceHeaders.currentRequestId(), instance);
    }

    // Stored alongside the private artifacts, outside the APG: event stream and retry checkpoints.
    public void saveApprovedPreview(String id, AiProblemGenerationPreviewVO preview) {
        db.update("""
                INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,created_at)
                VALUES (?, 'DRAFT_PREVIEW_V1', ?, CURRENT_TIMESTAMP)
                """, id, json.writeValueAsString(preview));
    }

    /** Private approval snapshot. Never copied into client responses or model checkpoints. */
    public void saveApprovedPackage(String id, String approved) {
        db.update("""
                INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,created_at)
                VALUES (?, 'APPROVED_PACKAGE_V1', ?, CURRENT_TIMESTAMP)
                """, id, approved);
    }

    public String approvedPackage(String id) {
        var rows = db.query("""
                SELECT raw_response FROM oj_ai_generation_call
                WHERE generation_id=? AND stage='APPROVED_PACKAGE_V1' ORDER BY id LIMIT 1
                """, (rs, n) -> rs.getString(1), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public String generatorRetryCause(String id) {
        var rows = db.query("""
                SELECT parent.last_error FROM oj_ai_task child
                JOIN oj_ai_task parent ON parent.id=child.parent_id AND parent.user_id=child.user_id
                WHERE child.id=? AND parent.last_error IN ('GENERATOR_INVALID','GENERATOR_DUPLICATE')
                """, (rs, n) -> rs.getString(1), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public AiProblemGenerationPreviewVO approvedPreview(String id) {
        var rows = db.query("""
                SELECT raw_response FROM oj_ai_generation_call
                WHERE generation_id=? AND stage='DRAFT_PREVIEW_V1' ORDER BY id LIMIT 1
                """, (rs, n) -> json.readValue(rs.getString(1), AiProblemGenerationPreviewVO.class), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public void resumeApprovedDraft(String id) {
        requireCapacity(id, "PROBLEM");
        int changed = db.update("""
                UPDATE oj_ai_task SET state='WAITING_DISPATCH',dispatch_state='PENDING',call_started=0,
                  next_dispatch_at=CURRENT_TIMESTAMP(6),next_attempt_at=CURRENT_TIMESTAMP(6),
                  deadline_at=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)),updated_at=CURRENT_TIMESTAMP(6)
                WHERE id=? AND kind='PROBLEM' AND state='DONE' AND call_in_flight=0 AND generation_calls=1
                """, dispatch.getTotalBudgetMs() * 1000, id);
        if (changed != 1) throw new BusinessException(409, "Draft has already been handled");
    }

    private void requireCapacity(String id, String kind) {
        Long pending = db.queryForObject("SELECT COUNT(*) FROM oj_ai_task WHERE state IN "
                + "('WAITING_DISPATCH','READY','CLAIMED','WAITING_RESOURCE')", Long.class);
        if (pending >= Math.max(1, properties.getMaxConcurrentJobs()) + Math.max(1, properties.getMaxQueuedJobs())) {
            throw new BusinessException(429, "AI task capacity is full; try again later");
        }
        String table = businessTable(kind);
        Long userId = db.queryForObject("SELECT user_id FROM " + table + " WHERE id=?", Long.class, id);
        Long userPending = db.queryForObject("SELECT COUNT(*) FROM oj_ai_task WHERE user_id=? AND state IN "
                + "('WAITING_DISPATCH','READY','CLAIMED','WAITING_RESOURCE')", Long.class, userId);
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
        var rows = db.queryForList("SELECT state,kind,last_error,retry_id,retry_key,manual_retries FROM oj_ai_task WHERE id=? FOR UPDATE", id);
        if (rows.isEmpty() || !("UNCERTAIN".equals(rows.getFirst().get("state"))
                || ("FAILED".equals(rows.getFirst().get("state")) && "PROBLEM".equals(rows.getFirst().get("kind"))
                    && retryableProblemError((String) rows.getFirst().get("last_error"))))) {
            throw new BusinessException(409, "This AI attempt cannot be manually retried");
        }
        var row = rows.getFirst();
        if (row.get("retry_id") != null) {
            String childReason = db.queryForObject("SELECT retry_reason FROM oj_ai_task WHERE id=?", String.class, row.get("retry_id"));
            if (!retryKey(key).equals(row.get("retry_key")) || !request.getReason().equals(childReason)) {
                throw new BusinessException(409, "This attempt already has a different manual retry");
            }
            return (String) row.get("retry_id");
        }
        if (((Number) row.get("manual_retries")).intValue() >= dispatch.getMaxManualRetries()) {
            throw new BusinessException(429, "AI manual retry budget exhausted");
        }
        return null;
    }

    public void linkRetry(String original, String next, String key, String reason) {
        var row = db.queryForMap("SELECT root_id,manual_retries FROM oj_ai_task WHERE id=? FOR UPDATE", original);
        db.update("UPDATE oj_ai_task SET parent_id=?,root_id=?,manual_retries=?,retry_reason=? WHERE id=?", original,
                row.get("root_id") == null ? original : row.get("root_id"), ((Number) row.get("manual_retries")).intValue() + 1, reason, next);
        db.update("UPDATE oj_ai_task SET retry_id=?,retry_key=? WHERE id=?", next, retryKey(key), original);
        if (original.startsWith("apg_") && next.startsWith("apg_")) {
            // Copy only within the same authorized, immutable retry intent. No public payload is accepted.
            String saved = priorCheckpoint(original);
            if (saved == null) return;
            db.update("""
                    INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,created_at)
                    SELECT child.id,'RESUME_V1',?,CURRENT_TIMESTAMP
                    FROM oj_ai_problem_generation parent
                    JOIN oj_ai_problem_generation child ON child.id=? AND child.user_id=parent.user_id
                      AND child.request_hash=parent.request_hash
                    WHERE parent.id=? AND child.package_json IS NULL
                    """, saved, next, original);
        }
    }

    private String priorCheckpoint(String id) {
        var rows = db.query("""
                SELECT c.raw_response,t.last_error FROM oj_ai_generation_call c
                JOIN oj_ai_task t ON t.id=c.generation_id
                WHERE c.generation_id=? AND c.stage='RESUME_V1' ORDER BY c.id DESC LIMIT 1
                """, (rs, index) -> new String[]{rs.getString(1), rs.getString(2)}, id);
        if (rows.isEmpty()) return null;
        try {
            // Legacy pre-review failures do not identify which sample, spec or program failed.
            // Replaying all seven artifacts would reproduce the same failure without a new draft.
            if ("AI_TASK_FAILED".equals(rows.getFirst()[1]) || isDraftSampleFailure(rows.getFirst()[1])) return null;
            var checkpoint = json.readTree(rows.getFirst()[0]);
            String code = rows.getFirst()[1];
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
            db.update("DELETE FROM oj_ai_generation_call WHERE generation_id=? AND stage='RESUME_V1'", id);
            String saved = ProblemCheckpoint.encode(json, node);
            if (saved != null) db.update("""
                    INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,created_at)
                    VALUES (?,'RESUME_V1',?,CURRENT_TIMESTAMP)
                    """, id, saved);
        });
    }

    public int resumeCandidateCount(String id) {
        String saved = priorCheckpoint(id);
        return saved == null ? 0 : json.readTree(saved).path("artifacts").size();
    }

    private static String retryKey(String value) { return DigestUtil.sha256Hex(value); }

    public AiTaskExecutionVO execution(String id) {
        var rows = db.query("""
                SELECT root_id,parent_id,retry_id,manual_retries,dispatch_attempts,attempts,spec_calls,
                  generation_calls,repair_calls,deadline_at,retry_reason,last_request_id,
                  TIMESTAMPDIFF(MICROSECOND,CURRENT_TIMESTAMP(6),deadline_at)/1000,
                  -- Elapsed time stays inside one clock. The business row mixes JVM
                  -- timestamps with database timestamps, so pairing its created_at
                  -- with deadline_at can be negative when the two hosts disagree.
                  TIMESTAMPDIFF(MICROSECOND,created_at,
                    CASE WHEN state IN ('DONE','FAILED','UNCERTAIN')
                      THEN COALESCE(updated_at, CURRENT_TIMESTAMP(6)) ELSE CURRENT_TIMESTAMP(6) END)/1000
                FROM oj_ai_task WHERE id=?
                """, (r, n) -> new AiTaskExecutionVO(r.getString(1), r.getString(2), r.getString(3),
                r.getInt(4), dispatch.getMaxManualRetries(), r.getInt(5), r.getInt(6), r.getInt(7), r.getInt(8), r.getInt(9),
                r.getTimestamp(10) == null ? null : r.getTimestamp(10).toLocalDateTime(), Math.max(0L, r.getLong(13)),
                Math.max(0L, r.getLong(14)), r.getString(11), r.getString(12)), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<Delivery> dueDispatch() {
        return db.query("""
                SELECT id,kind,dispatch_attempts FROM oj_ai_task WHERE dispatch_state='PENDING'
                  AND next_dispatch_at<=CURRENT_TIMESTAMP(6)
                  AND (dispatch_until IS NULL OR dispatch_until<=CURRENT_TIMESTAMP(6))
                ORDER BY created_at,id LIMIT ?
                """, (r, n) -> new Delivery(r.getString(1), r.getString(2), r.getInt(3)), dispatch.getBatchSize());
    }

    public boolean claimDispatch(String id, String owner) {
        return db.update("""
                UPDATE oj_ai_task SET dispatch_owner=?,dispatch_until=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)),
                  dispatch_attempts=dispatch_attempts+1 WHERE id=? AND dispatch_state='PENDING'
                  AND next_dispatch_at<=CURRENT_TIMESTAMP(6)
                  AND (dispatch_until IS NULL OR dispatch_until<=CURRENT_TIMESTAMP(6))
                """, owner, dispatch.getPublishLeaseMs() * 1000, id) == 1;
    }

    public void dispatched(String id, String owner, String error, long retryMs) {
        db.update("""
                UPDATE oj_ai_task SET dispatch_state=?,dispatch_owner=NULL,dispatch_until=NULL,last_error=?,
                  next_dispatch_at=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)),updated_at=CURRENT_TIMESTAMP(6)
                WHERE id=? AND dispatch_owner=? AND dispatch_state='PENDING'
                """, error == null ? "SENT" : "PENDING", error, retryMs * 1000, id, owner);
    }

    /** Called before ACK. A duplicate delivery cannot reset a running/terminal task. */
    public void receive(AiTaskMessage message) {
        transactions.executeWithoutResult(tx -> {
            var rows = db.queryForList("SELECT kind,state FROM oj_ai_task WHERE id=? FOR UPDATE", message.generationId());
            if (rows.isEmpty() || !message.kind().equals(rows.getFirst().get("kind"))) {
                throw new IllegalArgumentException("AI dispatch identity does not match a persisted task");
            }
            if (!"WAITING_DISPATCH".equals(rows.getFirst().get("state"))) return;
            db.update("UPDATE oj_ai_task SET state='READY',dispatch_state='DONE',dispatch_owner=NULL,dispatch_until=NULL,"
                    + "updated_at=CURRENT_TIMESTAMP(6) WHERE id=?", message.generationId());
            progress(message.generationId(), message.kind(), "QUEUED", "QUEUED", null, false);
        });
    }

    public List<String> ready() {
        return db.queryForList("SELECT id FROM oj_ai_task WHERE state IN ('READY','WAITING_RESOURCE') "
                + "AND next_attempt_at<=CURRENT_TIMESTAMP(6) ORDER BY created_at,id LIMIT ?", String.class, dispatch.getBatchSize());
    }

    public AiTaskClaim claim(String id) {
        return transactions.execute(tx -> {
            lockAdmission();
            if (db.queryForObject("SELECT COUNT(*) FROM oj_ai_task WHERE state='CLAIMED' AND lease_until>CURRENT_TIMESTAMP(6)",
                    Integer.class) >= Math.max(1, properties.getMaxConcurrentJobs())) return null;
            String owner = UUID.randomUUID().toString();
            if (db.update("""
                    UPDATE oj_ai_task SET state='CLAIMED',owner=?,fencing_token=fencing_token+1,attempts=attempts+1,
                      lease_until=LEAST(deadline_at,TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6))),updated_at=CURRENT_TIMESTAMP(6)
                    WHERE id=? AND state IN ('READY','WAITING_RESOURCE')
                      AND (attempts<? OR (kind='PROBLEM' AND generation_calls=1 AND call_started=0 AND state='READY'))
                      AND call_started=0 AND next_attempt_at<=CURRENT_TIMESTAMP(6) AND deadline_at>CURRENT_TIMESTAMP(6)
                    """, owner, dispatch.getLeaseMs() * 1000, id, dispatch.getMaxAttempts()) != 1) return null;
            AiTaskClaim claim = db.queryForObject("SELECT kind,fencing_token,attempts FROM oj_ai_task WHERE id=?",
                    (r, n) -> new AiTaskClaim(id, r.getString(1), owner, r.getLong(2), r.getInt(3)), id);
            progress(id, claim.kind(), "GENERATING", "PREPARING", null, false);
            return claim;
        });
    }

    public boolean renew(AiTaskClaim claim) {
        return db.update("""
                UPDATE oj_ai_task SET lease_until=LEAST(deadline_at,TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6))),updated_at=CURRENT_TIMESTAMP(6)
                WHERE id=? AND owner=? AND fencing_token=? AND state='CLAIMED' AND lease_until>CURRENT_TIMESTAMP(6)
                  AND deadline_at>CURRENT_TIMESTAMP(6)
                """, dispatch.getLeaseMs() * 1000, claim.generationId(), claim.owner(), claim.fencingToken()) == 1;
    }

    public void assertLease(AiTaskClaim claim) {
        assertDeadline(claim);
        if (db.queryForObject("SELECT COUNT(*) FROM oj_ai_task WHERE id=? AND owner=? AND fencing_token=? "
                + "AND state='CLAIMED' AND lease_until>CURRENT_TIMESTAMP(6)", Integer.class,
                claim.generationId(), claim.owner(), claim.fencingToken()) != 1) throw new StaleClaimException();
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
            db.update("UPDATE oj_ai_task SET state='DONE',owner=NULL,lease_until=NULL,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?",
                    claim.generationId());
        });
    }

    private record StoredStage(String requestId, int attempt, ProblemStage fact) {}

    // Local checks and Agent requests share a single append-only cursor. No model-call counters change.
    public void recordQuality(AiTaskClaim claim, ProblemStage fact) {
        if (!"PROBLEM".equals(claim.kind()) || fact.quality() == null) throw new IllegalArgumentException();
        write(claim, () -> {
            lockClaim(claim);
            db.update("""
                    INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,duration_ms,created_at)
                    VALUES (?,?,?,?,CURRENT_TIMESTAMP)
                    """, claim.generationId(), "APG:" + fact.stage(),
                    json.writeValueAsString(new StoredStage("quality", claim.attempt(), fact)), fact.durationMs());
        });
    }

    private List<StoredStage> storedStages(String id) {
        return db.query("""
                SELECT raw_response FROM oj_ai_generation_call
                WHERE generation_id=? AND stage LIKE 'APG:%' ORDER BY id
                """, (rs, index) -> json.readValue(rs.getString(1), StoredStage.class), id);
    }

    public List<AiProblemStageVO> problemStages(String id) {
        var result = new java.util.ArrayList<AiProblemStageVO>();
        for (var row : storedStages(id)) result.add(row.fact().view(result.size() + 1, row.attempt()));
        return result;
    }

    public record ProblemState(String status, String stage, int eventCount) {}

    public ProblemState ownedProblemStatus(String id, long owner) {
        var rows = db.query("""
                SELECT g.status,g.stage,(SELECT COUNT(*) FROM oj_ai_generation_call c
                  WHERE c.generation_id=g.id AND c.stage LIKE 'APG:%')
                FROM oj_ai_problem_generation g WHERE g.id=? AND g.user_id=?
                """, (rs, n) -> new ProblemState(rs.getString(1), rs.getString(2), rs.getInt(3)), id, owner);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    // Live and final snapshots share one ordered prefix per paid request.
    private void recordStages(AiTaskClaim claim, String requestId, List<ProblemStage> stages, String checkpoint) {
        if (stages.isEmpty() || !"PROBLEM".equals(claim.kind())) return;
        lockClaim(claim);
        String id = claim.generationId();
        String current = db.queryForObject("SELECT last_request_id FROM oj_ai_task WHERE id=?", String.class, id);
        if (!requestId.equals(current)) throw new StaleClaimException();
        var prefix = storedStages(id).stream().filter(row -> requestId.equals(row.requestId()))
                .map(StoredStage::fact).toList();
        if (stages.size() < prefix.size() || !prefix.equals(stages.subList(0, prefix.size()))) return;
        if (checkpoint != null) {
            db.update("DELETE FROM oj_ai_generation_call WHERE generation_id=? AND stage='RESUME_V1'", id);
            db.update("""
                    INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,created_at)
                    VALUES (?,'RESUME_V1',?,CURRENT_TIMESTAMP)
                    """, id, checkpoint);
        }
        for (var fact : stages.subList(prefix.size(), stages.size())) {
            db.update("""
                    INSERT INTO oj_ai_generation_call(generation_id,stage,raw_response,duration_ms,created_at)
                    VALUES (?,?,?,?,CURRENT_TIMESTAMP)
                    """, id, "APG:" + fact.stage(), json.writeValueAsString(new StoredStage(requestId, claim.attempt(), fact)),
                    fact.durationMs());
        }
    }

    /** Persist the paid-call boundary before sending; no timeout permits automatic replay. */
    public <T> T model(AiTaskClaim claim, String stage, Supplier<T> request) {
        boolean review = "SEMANTIC_REVIEW".equals(stage);
        if (review && !"PROBLEM".equals(claim.kind())) throw new IllegalArgumentException("Invalid review task");
        boolean tests = "GENERATE_TESTS".equals(stage);
        if (tests && !"PROBLEM".equals(claim.kind())) throw new IllegalArgumentException("Invalid test task");
        String counter = switch (stage) { case "SPEC" -> "spec_calls"; case "GENERATE", "GENERATE_TESTS", "SEMANTIC_REVIEW" -> "generation_calls";
            case "DETERMINISTIC_REPAIR" -> "repair_calls"; default -> throw new IllegalArgumentException("Unknown AI stage"); };
        String requestId = UUID.randomUUID().toString();
        var checkpoint = "PROBLEM".equals(claim.kind()) && "GENERATE".equals(stage)
                ? new ProblemCheckpoint(priorCheckpoint(claim.generationId())) : null;
        boolean previous = write(claim, () -> {
            lockClaim(claim);
            boolean called = Boolean.TRUE.equals(db.queryForObject("SELECT call_started FROM oj_ai_task WHERE id=?", Boolean.class, claim.generationId()));
            int maximum = counter.equals("repair_calls") ? dispatch.getMaxRepairCalls() : 1;
            if (tests) maximum = 2;
            // Draft, approved test plan, then one review per package.
            if (review) maximum = 3 + db.queryForObject("SELECT repair_calls FROM oj_ai_task WHERE id=?",
                    Integer.class, claim.generationId());
            if (db.queryForObject("SELECT " + counter + " FROM oj_ai_task WHERE id=?", Integer.class, claim.generationId()) >= maximum) {
                throw new AiTaskBudgetExceededException("AI_STAGE_BUDGET_EXHAUSTED");
            }
            db.update("UPDATE oj_ai_task SET " + counter + "=" + counter + "+1,last_request_id=? WHERE id=?", requestId, claim.generationId());
            db.update("UPDATE oj_ai_task SET call_started=1,call_in_flight=1,call_stage=? WHERE id=?", stage, claim.generationId());
            return called;
        });
        long started = System.nanoTime();
        String outcome = "UNKNOWN";
        var stages = new java.util.ArrayList<ProblemStage>();
        try {
            long remaining = remainingMs(claim.generationId());
            long duration = Math.min(remaining, Math.max(1, properties.getTimeoutSeconds()) * 1000L);
            if (counter.equals("repair_calls")) duration = Math.min(duration, dispatch.getRepairBudgetMs());
            var invocation = new AiInvocation(claim.generationId(), claim.attempt(), requestId,
                    System.currentTimeMillis() + duration, System.nanoTime() + duration * 1_000_000, stages,
                    (snapshot, data) -> write(claim, () -> recordStages(claim, requestId, snapshot,
                            checkpoint == null ? null : data)), checkpoint, dispatch.getMaxProblemModelCalls());
            T result = AiInvocation.call(invocation, request);
            write(claim, () -> {
                recordStages(claim, requestId, stages, checkpoint == null ? null : checkpoint.latest());
                db.update("UPDATE oj_ai_task SET call_in_flight=0 WHERE id=?", claim.generationId());
            });
            outcome = "RECEIVED";
            return result;
        } catch (AiAgentCallException failure) {
            outcome = failure.outcome().name();
            if (!stages.isEmpty()) write(claim, () -> recordStages(claim, requestId, stages,
                    checkpoint == null ? null : checkpoint.latest()));
            if (failure.outcome() == AiAgentCallException.Outcome.REVIEW_FAILED) {
                outcome = "REJECTED";
                write(claim, () -> db.update("UPDATE oj_ai_task SET call_in_flight=0 WHERE id=?", claim.generationId()));
            } else if (failure.outcome() != AiAgentCallException.Outcome.UNKNOWN) {
                write(claim, () -> db.update("UPDATE oj_ai_task SET call_started=?,call_in_flight=0," + counter + "=" + counter + "-1 WHERE id=?", previous, claim.generationId()));
            }
            throw failure;
        } catch (StaleClaimException stale) { outcome = "STALE"; throw stale;
        } catch (RuntimeException failure) {
            outcome = "REJECTED";
            // A received response rejected by deterministic protocol validation is final, not a retry.
            write(claim, () -> db.update("UPDATE oj_ai_task SET call_in_flight=0 WHERE id=?", claim.generationId()));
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
            var row = db.queryForMap("SELECT call_started,call_in_flight FROM oj_ai_task WHERE id=?", claim.generationId());
            boolean called = flag(row.get("call_started"));
            boolean unknown = flag(row.get("call_in_flight"));
            boolean capacity = failure instanceof AiAgentCallException call && call.outcome() == AiAgentCallException.Outcome.NOT_ACCEPTED;
            if (capacity && !called && claim.attempt() < dispatch.getMaxAttempts()) {
                db.update("""
                        UPDATE oj_ai_task SET state='WAITING_RESOURCE',owner=NULL,lease_until=NULL,last_error='AGENT_CAPACITY',
                          next_attempt_at=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)) WHERE id=?
                        """, dispatch.getRetryMs() * 1000, claim.generationId());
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
        for (String id : db.queryForList("SELECT id FROM oj_ai_task WHERE state IN "
                + "('WAITING_DISPATCH','READY','CLAIMED','WAITING_RESOURCE') AND deadline_at<=CURRENT_TIMESTAMP(6) LIMIT ?",
                String.class, dispatch.getBatchSize())) {
            transactions.executeWithoutResult(tx -> {
                var rows = db.queryForList("SELECT kind,call_in_flight FROM oj_ai_task WHERE id=? AND state IN "
                        + "('WAITING_DISPATCH','READY','CLAIMED','WAITING_RESOURCE') AND deadline_at<=CURRENT_TIMESTAMP(6) FOR UPDATE", id);
                if (rows.isEmpty()) return;
                var row = rows.getFirst();
                boolean unknown = flag(row.get("call_in_flight"));
                terminal(id, (String) row.get("kind"), unknown ? "UNCERTAIN" : "FAILED", unknown ? "MODEL_RESULT_UNCERTAIN" : "DEADLINE_EXCEEDED");
            });
        }
        for (String id : db.queryForList("SELECT id FROM oj_ai_task WHERE state='CLAIMED' "
                + "AND lease_until<=CURRENT_TIMESTAMP(6) ORDER BY lease_until LIMIT ?", String.class, dispatch.getBatchSize())) {
            transactions.executeWithoutResult(tx -> {
                var rows = db.queryForList("SELECT kind,attempts,call_started FROM oj_ai_task WHERE id=? AND state='CLAIMED' "
                        + "AND lease_until<=CURRENT_TIMESTAMP(6) FOR UPDATE", id);
                if (rows.isEmpty()) return;
                var row = rows.getFirst();
                String kind = (String) row.get("kind");
                if (flag(row.get("call_started"))) {
                    terminal(id, kind, "UNCERTAIN", "MODEL_RESULT_UNCERTAIN");
                    recovered(id, "UNCERTAIN");
                } else if (((Number) row.get("attempts")).intValue() >= dispatch.getMaxAttempts()) {
                    terminal(id, kind, "FAILED", "SAFE_RECOVERY_EXHAUSTED");
                    recovered(id, "EXHAUSTED");
                } else {
                    db.update("UPDATE oj_ai_task SET state='READY',owner=NULL,lease_until=NULL,fencing_token=fencing_token+1,"
                            + "next_attempt_at=CURRENT_TIMESTAMP(6),updated_at=CURRENT_TIMESTAMP(6) WHERE id=?", id);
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
        Long remaining = db.queryForObject("SELECT TIMESTAMPDIFF(MICROSECOND,CURRENT_TIMESTAMP(6),deadline_at) / 1000 FROM oj_ai_task WHERE id=?", Long.class, id);
        if (remaining == null || remaining <= 0) throw new AiTaskBudgetExceededException("DEADLINE_EXCEEDED");
        return remaining;
    }

    private void assertDeadline(AiTaskClaim claim) { remainingMs(claim.generationId()); }

    private void terminal(String id, String kind, String state, String code) {
        db.update("UPDATE oj_ai_task SET state=?,owner=NULL,lease_until=NULL,fencing_token=fencing_token+1,last_error=?,"
                + "updated_at=CURRENT_TIMESTAMP(6) WHERE id=?", state, code, id);
        progress(id, kind, state, state, code, true);
    }

    private void progress(String id, String kind, String status, String stage, String error, boolean terminal) {
        String table = businessTable(kind);
        int changed = db.update("UPDATE " + table + " SET status=?,stage=?,error_message=?,"
                + "started_at=CASE WHEN ?='GENERATING' THEN COALESCE(started_at,CURRENT_TIMESTAMP(6)) ELSE started_at END,"
                + "finished_at=CASE WHEN ? THEN CURRENT_TIMESTAMP(6) ELSE NULL END WHERE id=?", status, stage, error, status, terminal, id);
        if (changed != 1) throw new IllegalStateException("Missing AI business task");
    }

    private static String businessTable(String kind) {
        return switch (kind) { case "INPUT" -> "oj_ai_test_generation"; case "PROBLEM" -> "oj_ai_problem_generation";
            default -> throw new IllegalArgumentException("Unknown AI task kind"); };
    }

    private void lockClaim(AiTaskClaim claim) {
        if (db.queryForList("SELECT id FROM oj_ai_task WHERE id=? AND owner=? AND fencing_token=? "
                + "AND state='CLAIMED' AND lease_until>CURRENT_TIMESTAMP(6) FOR UPDATE", claim.generationId(), claim.owner(), claim.fencingToken()).isEmpty()) {
            throw new StaleClaimException();
        }
    }

    private static boolean flag(Object value) { return Boolean.TRUE.equals(value) || value instanceof Number n && n.intValue() != 0; }

    public record Delivery(String id, String kind, int attempts) { }
    public static class StaleClaimException extends RuntimeException { }
}
