package com.example.problem.ai.task;

import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.problem.ai.AiAgentCallException;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Durable execution handoff and Outbox share the same problem-owned journal row. */
@Component
public class AiTaskStore {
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
        db.update("INSERT INTO oj_ai_task(id,kind,state) VALUES (?,?,'WAITING_DISPATCH')", id, kind);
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
            String owner = UUID.randomUUID().toString();
            if (db.update("""
                    UPDATE oj_ai_task SET state='CLAIMED',owner=?,fencing_token=fencing_token+1,attempts=attempts+1,
                      lease_until=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)),updated_at=CURRENT_TIMESTAMP(6)
                    WHERE id=? AND state IN ('READY','WAITING_RESOURCE') AND attempts<?
                      AND call_started=0 AND next_attempt_at<=CURRENT_TIMESTAMP(6)
                    """, owner, dispatch.getLeaseMs() * 1000, id, dispatch.getMaxAttempts()) != 1) return null;
            AiTaskClaim claim = db.queryForObject("SELECT kind,fencing_token,attempts FROM oj_ai_task WHERE id=?",
                    (r, n) -> new AiTaskClaim(id, r.getString(1), owner, r.getLong(2), r.getInt(3)), id);
            progress(id, claim.kind(), "GENERATING", "PREPARING", null, false);
            return claim;
        });
    }

    public boolean renew(AiTaskClaim claim) {
        return db.update("""
                UPDATE oj_ai_task SET lease_until=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)),updated_at=CURRENT_TIMESTAMP(6)
                WHERE id=? AND owner=? AND fencing_token=? AND state='CLAIMED' AND lease_until>CURRENT_TIMESTAMP(6)
                """, dispatch.getLeaseMs() * 1000, claim.generationId(), claim.owner(), claim.fencingToken()) == 1;
    }

    public void assertLease(AiTaskClaim claim) {
        if (db.queryForObject("SELECT COUNT(*) FROM oj_ai_task WHERE id=? AND owner=? AND fencing_token=? "
                + "AND state='CLAIMED' AND lease_until>CURRENT_TIMESTAMP(6)", Integer.class,
                claim.generationId(), claim.owner(), claim.fencingToken()) != 1) throw new StaleClaimException();
    }

    /** Fence at commit: external sandbox calls may run here without locking the lease row. */
    public <T> T write(AiTaskClaim claim, Supplier<T> action) {
        return transactions.execute(tx -> {
            assertLease(claim);
            T result = action.get();
            lockClaim(claim);
            return result;
        });
    }

    public void write(AiTaskClaim claim, Runnable action) { write(claim, () -> { action.run(); return null; }); }

    public void finish(AiTaskClaim claim, Runnable result) {
        transactions.executeWithoutResult(tx -> {
            assertLease(claim);
            result.run();
            lockClaim(claim);
            db.update("UPDATE oj_ai_task SET state='DONE',owner=NULL,lease_until=NULL,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?",
                    claim.generationId());
        });
    }

    /** Persist the paid-call boundary before sending; no timeout permits automatic replay. */
    public <T> T model(AiTaskClaim claim, String stage, Supplier<T> request) {
        boolean previous = write(claim, () -> {
            lockClaim(claim);
            boolean called = Boolean.TRUE.equals(db.queryForObject("SELECT call_started FROM oj_ai_task WHERE id=?", Boolean.class, claim.generationId()));
            db.update("UPDATE oj_ai_task SET call_started=1,call_in_flight=1,call_stage=? WHERE id=?", stage, claim.generationId());
            return called;
        });
        try {
            T result = request.get();
            write(claim, () -> db.update("UPDATE oj_ai_task SET call_in_flight=0 WHERE id=?", claim.generationId()));
            return result;
        } catch (AiAgentCallException failure) {
            if (failure.outcome() == AiAgentCallException.Outcome.NOT_ACCEPTED) {
                write(claim, () -> db.update("UPDATE oj_ai_task SET call_started=?,call_in_flight=0 WHERE id=?", previous, claim.generationId()));
            }
            throw failure;
        } catch (StaleClaimException stale) { throw stale;
        } catch (RuntimeException failure) {
            // A received response rejected by deterministic protocol validation is final, not a retry.
            write(claim, () -> db.update("UPDATE oj_ai_task SET call_in_flight=0 WHERE id=?", claim.generationId()));
            throw failure;
        }
    }

    public void failed(AiTaskClaim claim, Exception failure) {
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
                String code = unknown ? "MODEL_RESULT_UNCERTAIN" : capacity ? "CAPACITY_REJECTED" : "AI_TASK_FAILED";
                terminal(claim.generationId(), claim.kind(), unknown ? "UNCERTAIN" : "FAILED", code);
            }
        });
    }

    /** Only expired claims are touched. Any prior accepted call makes replay unsafe. */
    public void recoverExpired() {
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
                } else if (((Number) row.get("attempts")).intValue() >= dispatch.getMaxAttempts()) {
                    terminal(id, kind, "FAILED", "SAFE_RECOVERY_EXHAUSTED");
                } else {
                    db.update("UPDATE oj_ai_task SET state='READY',owner=NULL,lease_until=NULL,fencing_token=fencing_token+1,"
                            + "next_attempt_at=CURRENT_TIMESTAMP(6),updated_at=CURRENT_TIMESTAMP(6) WHERE id=?", id);
                    progress(id, kind, "QUEUED", "QUEUED", null, false);
                }
            });
        }
    }

    private void terminal(String id, String kind, String state, String code) {
        db.update("UPDATE oj_ai_task SET state=?,owner=NULL,lease_until=NULL,fencing_token=fencing_token+1,last_error=?,"
                + "updated_at=CURRENT_TIMESTAMP(6) WHERE id=?", state, code, id);
        progress(id, kind, state, state, code, true);
    }

    private void progress(String id, String kind, String status, String stage, String error, boolean terminal) {
        String table = switch (kind) { case "INPUT" -> "oj_ai_test_generation"; case "PROBLEM" -> "oj_ai_problem_generation";
            default -> throw new IllegalArgumentException("Unknown AI task kind"); };
        int changed = db.update("UPDATE " + table + " SET status=?,stage=?,error_message=?,"
                + "started_at=CASE WHEN ?='GENERATING' THEN COALESCE(started_at,CURRENT_TIMESTAMP(6)) ELSE started_at END,"
                + "finished_at=CASE WHEN ? THEN CURRENT_TIMESTAMP(6) ELSE NULL END WHERE id=?", status, stage, error, status, terminal, id);
        if (changed != 1) throw new IllegalStateException("Missing AI business task");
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
