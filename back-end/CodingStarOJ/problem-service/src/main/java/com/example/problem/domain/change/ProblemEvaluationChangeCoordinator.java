package com.example.problem.domain.change;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.contest.ContestFactsDirectory;
import com.example.common.exception.BusinessException;
import com.example.common.submission.SubmissionEvaluationChangesDirectory;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.submission.EvaluationChangeCommand;
import com.example.pojo.submission.EvaluationChangeReceipt;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.domain.LocalProblemEvaluationDirectory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** No transaction crosses a participant call. A fenced short transaction records each receipt. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProblemEvaluationChangeCoordinator {
    private final JdbcTemplate db;
    private final PlatformTransactionManager manager;
    private final ContestFactsDirectory contests;
    private final SubmissionEvaluationChangesDirectory submissions;
    private final ProblemMapper problems;
    private final ProblemEvaluationPlanWriter writer;
    private final ObjectMapper json;
    private final Clock clock;

    public void runDue() {
        var ids=db.queryForList("""
                SELECT id FROM oj_problem_evaluation_change o WHERE state<>'FAILED' AND next_attempt_at<=?
                AND (lease_until IS NULL OR lease_until<=?)
                AND (state<>'APPLIED' OR cache_dirty=1 OR EXISTS(SELECT 1 FROM oj_problem_evaluation_scope s WHERE s.operation_id=o.id AND s.pending>0))
                ORDER BY sequence_id LIMIT 10
                """,String.class,now(),now());
        ids.forEach(this::advance);
    }

    public void resume(String id) {
        db.update("UPDATE oj_problem_evaluation_change SET next_attempt_at=? WHERE id=? AND (lease_until IS NULL OR lease_until<=?)",now(),id,now());
        advance(id);
    }

    private void advance(String id) {
        for (int step=0;step<4;step++) {
            String owner=UUID.randomUUID().toString();
            if (db.update("""
                    UPDATE oj_problem_evaluation_change SET lease_owner=?,lease_until=?,fencing_token=fencing_token+1
                    WHERE id=? AND state<>'FAILED' AND next_attempt_at<=? AND (lease_until IS NULL OR lease_until<=?)
                    """,owner,now().plusSeconds(60),id,now(),now())!=1) return;
            var op=operation(id);
            if (!owner.equals(op.owner())) return;
            try {
                boolean moved=switch (op.state()) {
                    case "SCOPING" -> scope(op);
                    case "PREPARING" -> prepare(op);
                    case "APPLYING" -> apply(op);
                    case "CONFIRMING" -> confirm(op);
                    case "APPLIED" -> observe(op);
                    default -> throw new IllegalStateException("Unknown evaluation change phase");
                };
                if (!moved) return;
            } catch (Exception error) {
                db.update("""
                        UPDATE oj_problem_evaluation_change SET lease_owner=NULL,lease_until=NULL,attempts=attempts+1,
                        next_attempt_at=?,last_error='DEPENDENCY_UNAVAILABLE',updated_at=?
                        WHERE id=? AND lease_owner=? AND fencing_token=? AND lease_until>?
                        """,now().plusSeconds(Math.min(60,1L<<Math.min(op.attempts(),6))),now(),id,owner,op.fence(),now());
                log.warn("Evaluation change deferred: operation={}, problem={}, phase={}, failure={}",id,op.problemId(),op.state(),error.getClass().getSimpleName());
                return;
            }
        }
    }

    private boolean scope(Operation op) {
        var waiting=db.queryForList("SELECT contest_id FROM oj_problem_evaluation_scope WHERE operation_id=? AND command_json='{}' ORDER BY contest_id LIMIT 1",Long.class,op.id());
        if (waiting.isEmpty()) return transition(op,"PREPARING",() -> { });
        Long contestId=waiting.getFirst();
        var scoring=contests.scoringContext(contestId,op.problemId());
        if (!contestId.equals(scoring.contestId()) || !op.problemId().equals(scoring.problemId())) throw new BusinessException(503,"CONTEST_SCOPE_UNAVAILABLE");
        String requestId=UUID.nameUUIDFromBytes((op.id()+":"+contestId).getBytes(StandardCharsets.UTF_8)).toString();
        var command=new EvaluationChangeCommand(requestId,contestId,op.problemId(),op.target(),scoring.scoringMode(),scoring.problemScore(),op.sequence());
        return transition(op,"SCOPING",() -> db.update("UPDATE oj_problem_evaluation_scope SET command_json=? WHERE operation_id=? AND contest_id=?",
                json.writeValueAsString(command),op.id(),contestId));
    }

    private boolean prepare(Operation op) {
        var pending=scopes(op,"prepared=0");
        if (pending.isEmpty()) return transition(op,"APPLYING",() -> { });
        var command=pending.getFirst();
        var receipt=submissions.prepare(command);
        validate(command,receipt,List.of("PREPARING","PREPARED"));
        return transition(op,"PREPARING",() -> saveReceipt(op,command,receipt,receipt.outcome().equals("PREPARED"),false));
    }

    private boolean apply(Operation op) {
        return transition(op,"CONFIRMING",() -> {
            writer.apply(op.problemId(),op.sequence(),op.base(),op.target(),json.readValue(op.plan(),EvaluationChangePlan.class));
            db.update("UPDATE oj_problem_evaluation_change SET effective_at=? WHERE id=?",now(),op.id());
        });
    }

    private boolean confirm(Operation op) {
        if (op.cacheDirty()) writer.invalidateCaches();
        var pending=scopes(op,"committed=0");
        if (pending.isEmpty()) return transition(op,"APPLIED",() -> db.update("UPDATE oj_problem_evaluation_change SET cache_dirty=0 WHERE id=?",op.id()));
        var command=pending.getFirst();
        var receipt=submissions.commit(command);
        validate(command,receipt,List.of("COMMITTED"));
        return transition(op,"CONFIRMING",() -> {
            saveReceipt(op,command,receipt,true,true);
            db.update("UPDATE oj_problem_evaluation_change SET cache_dirty=0 WHERE id=?",op.id());
        });
    }

    private boolean observe(Operation op) {
        if (op.cacheDirty()) writer.invalidateCaches();
        var pending=scopes(op,"pending>0");
        if (pending.isEmpty()) return transition(op,"APPLIED",() -> db.update("UPDATE oj_problem_evaluation_change SET cache_dirty=0 WHERE id=?",op.id()));
        var command=pending.getFirst();
        var receipt=submissions.status(command);
        validate(command,receipt,List.of("COMMITTED"));
        return transition(op,"APPLIED",() -> {
            saveReceipt(op,command,receipt,true,true);
            db.update("UPDATE oj_problem_evaluation_change SET cache_dirty=0 WHERE id=?",op.id());
        });
    }

    private List<EvaluationChangeCommand> scopes(Operation op,String condition) {
        return db.query("SELECT command_json FROM oj_problem_evaluation_scope WHERE operation_id=? AND "+condition+" ORDER BY observed_at,contest_id LIMIT 1",
                (row,index) -> json.readValue(row.getString(1),EvaluationChangeCommand.class),op.id());
    }

    private void validate(EvaluationChangeCommand command,EvaluationChangeReceipt receipt,List<String> outcomes) {
        if (receipt==null || !command.requestId().equals(receipt.requestId()) || !outcomes.contains(receipt.outcome())
                || receipt.total()<0 || receipt.completed()<0 || receipt.superseded()<0 || receipt.pending()<0
                || receipt.total()!=receipt.completed()+receipt.superseded()+receipt.pending()) throw new BusinessException(503,"REJUDGE_RECEIPT_UNAVAILABLE");
    }

    private void saveReceipt(Operation op,EvaluationChangeCommand command,EvaluationChangeReceipt receipt,boolean prepared,boolean committed) {
        db.update("""
                UPDATE oj_problem_evaluation_scope SET prepared=?,committed=?,total=?,completed=?,superseded=?,pending=?,observed_at=?
                WHERE operation_id=? AND contest_id=?
                """,prepared,committed,receipt.total(),receipt.completed(),receipt.superseded(),receipt.pending(),now(),op.id(),command.contestId());
    }

    private boolean transition(Operation op,String next,Runnable localChange) {
        return Boolean.TRUE.equals(new TransactionTemplate(manager).execute(transaction -> {
            if (op.state().equals("APPLYING") && problems.lockById(op.problemId())==null) throw new BusinessException(503,"PROBLEM_NOT_FOUND");
            if (db.queryForList("SELECT id FROM oj_problem_evaluation_change WHERE id=? AND state=? AND lease_owner=? AND fencing_token=? AND lease_until>? FOR UPDATE",
                    String.class,op.id(),op.state(),op.owner(),op.fence(),now()).isEmpty()) return false;
            localChange.run();
            boolean updated=db.update("""
                    UPDATE oj_problem_evaluation_change SET state=?,last_error=NULL,updated_at=?,next_attempt_at=?,lease_owner=NULL,lease_until=NULL
                    WHERE id=? AND state=? AND lease_owner=? AND fencing_token=? AND lease_until>?
                    """,next,now(),next.equals("APPLIED") ? now().plusSeconds(2) : now(),op.id(),op.state(),op.owner(),op.fence(),now())==1;
            if (!updated) transaction.setRollbackOnly();
            return updated;
        }));
    }

    private Operation operation(String id) {
        return db.queryForObject("SELECT * FROM oj_problem_evaluation_change WHERE id=?",(row,index) ->
                new Operation(id,row.getLong("problem_id"),row.getLong("sequence_id"),row.getString("state"),row.getString("base_version"),
                        row.getString("target_version"),row.getString("plan_json"),row.getString("lease_owner"),row.getLong("fencing_token"),row.getInt("attempts"),row.getBoolean("cache_dirty")),id);
    }
    private LocalDateTime now() { return LocalDateTime.now(clock); }
    private record Operation(String id,Long problemId,long sequence,String state,String base,String target,String plan,String owner,long fence,int attempts,boolean cacheDirty) { }
}
