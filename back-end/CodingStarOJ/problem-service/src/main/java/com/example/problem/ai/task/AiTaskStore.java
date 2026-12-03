package com.example.problem.ai.task;

import cn.hutool.crypto.digest.DigestUtil;
import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.RetryAiTaskDTO;
import com.example.pojo.vo.AiTaskExecutionVO;
import com.example.problem.ai.AiAgentCallException;
import com.example.problem.ai.AiInvocation;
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

    public AiTaskStore(JdbcTemplate db, AiGenerationProperties properties, AiTaskProperties dispatch,
                       PlatformTransactionManager manager) {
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
        db.update("INSERT INTO oj_ai_task(id,kind,state,user_id,root_id,deadline_at) "
                + "SELECT ?,?,'WAITING_DISPATCH',user_id,?,TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)) FROM "
                + table + " WHERE id=?", id, kind, id, dispatch.getTotalBudgetMs() * 1000, id);
        log.info("ai.admission.staged task={} kind={} requestId={} instance={}", id, kind,
                com.example.common.http.ServiceHeaders.currentRequestId(), instance);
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
        var rows = db.queryForList("SELECT state,retry_id,retry_key,manual_retries FROM oj_ai_task WHERE id=? FOR UPDATE", id);
        if (rows.isEmpty() || !"UNCERTAIN".equals(rows.getFirst().get("state"))) {
            throw new BusinessException(409, "Only an uncertain AI attempt can be manually retried");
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
    }

    private static String retryKey(String value) { return DigestUtil.sha256Hex(value); }

    public AiTaskExecutionVO execution(String id) {
        var rows = db.query("""
                SELECT root_id,parent_id,retry_id,manual_retries,dispatch_attempts,attempts,spec_calls,
                  generation_calls,repair_calls,deadline_at,retry_reason,last_request_id,
                  TIMESTAMPDIFF(MICROSECOND,CURRENT_TIMESTAMP(6),deadline_at)/1000 FROM oj_ai_task WHERE id=?
                """, (r, n) -> new AiTaskExecutionVO(r.getString(1), r.getString(2), r.getString(3),
                r.getInt(4), dispatch.getMaxManualRetries(), r.getInt(5), r.getInt(6), r.getInt(7), r.getInt(8), r.getInt(9),
                r.getTimestamp(10) == null ? null : r.getTimestamp(10).toLocalDateTime(), Math.max(0L, r.getLong(13)),
                r.getString(11), r.getString(12)), id);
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
                    WHERE id=? AND state IN ('READY','WAITING_RESOURCE') AND attempts<?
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

    /** Persist the paid-call boundary before sending; no timeout permits automatic replay. */
    public <T> T model(AiTaskClaim claim, String stage, Supplier<T> request) {
        String counter = switch (stage) { case "SPEC" -> "spec_calls"; case "GENERATE" -> "generation_calls";
            case "DETERMINISTIC_REPAIR" -> "repair_calls"; default -> throw new IllegalArgumentException("Unknown AI stage"); };
        String requestId = UUID.randomUUID().toString();
        boolean previous = write(claim, () -> {
            lockClaim(claim);
            boolean called = Boolean.TRUE.equals(db.queryForObject("SELECT call_started FROM oj_ai_task WHERE id=?", Boolean.class, claim.generationId()));
            int maximum = counter.equals("repair_calls") ? dispatch.getMaxRepairCalls() : 1;
            if (db.queryForObject("SELECT " + counter + " FROM oj_ai_task WHERE id=?", Integer.class, claim.generationId()) >= maximum) {
                throw new AiTaskBudgetExceededException("AI_STAGE_BUDGET_EXHAUSTED");
            }
            db.update("UPDATE oj_ai_task SET " + counter + "=" + counter + "+1,last_request_id=? WHERE id=?", requestId, claim.generationId());
            db.update("UPDATE oj_ai_task SET call_started=1,call_in_flight=1,call_stage=? WHERE id=?", stage, claim.generationId());
            return called;
        });
        long started = System.nanoTime();
        String outcome = "UNKNOWN";
        try {
            long remaining = remainingMs(claim.generationId());
            long duration = Math.min(remaining, Math.max(1, properties.getTimeoutSeconds()) * 1000L);
            if (counter.equals("repair_calls")) duration = Math.min(duration, dispatch.getRepairBudgetMs());
            var invocation = new AiInvocation(claim.generationId(), claim.attempt(), requestId,
                    System.currentTimeMillis() + duration, System.nanoTime() + duration * 1_000_000);
            T result = AiInvocation.call(invocation, request);
            write(claim, () -> db.update("UPDATE oj_ai_task SET call_in_flight=0 WHERE id=?", claim.generationId()));
            outcome = "RECEIVED";
            return result;
        } catch (AiAgentCallException failure) {
            outcome = failure.outcome().name();
            if (failure.outcome() != AiAgentCallException.Outcome.UNKNOWN) {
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
                if (unknown && failure instanceof AiAgentCallException.ProblemFailure detail) code = detail.diagnostic();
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
