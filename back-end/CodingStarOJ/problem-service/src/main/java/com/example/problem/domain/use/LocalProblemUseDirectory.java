package com.example.problem.domain.use;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemUseDirectory;
import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.vo.ProblemUseReceipt;
import com.example.pojo.vo.ProblemUseReceipt.Outcome;
import com.example.problem.domain.LocalProblemEvaluationDirectory;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import cn.hutool.core.collection.ListUtil;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/** Transactions and locks belong exclusively to the problem owner; no remote call occurs here. */
@Service
@RequiredArgsConstructor
public class LocalProblemUseDirectory implements ProblemUseDirectory {
    private final JdbcTemplate db;
    private final PlatformTransactionManager transactions;
    private final LocalProblemEvaluationDirectory evaluations;
    private final ObjectMapper json;
    private final Clock clock;

    @Override
    public ProblemUseReceipt prepare(Long contestId, ProblemUseCommand command) {
        validate(command);
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction.execute(ignored -> {
            String payload = json.writeValueAsString(command);
            Head head = register(contestId, command, payload);
            if (head.version() > command.version()) return receipt(command, Outcome.SUPERSEDED, null);
            if (head.version() == command.version()) {
                if (!head.operationId().equals(command.operationId()) || !head.payload().equals(payload)) {
                    throw new BusinessException(409, "PROBLEM_USE_COMMAND_CONFLICT");
                }
                if (!head.state().equals("NEW")) return receipt(command, Outcome.valueOf(head.state()), head.error());
            } else {
                if (head.state().equals("PREPARED")) throw new BusinessException(409, "PROBLEM_USE_IN_PROGRESS");
                db.update("UPDATE oj_problem_contest_operation SET operation_id=?,change_version=?,payload_json=?,state='NEW',last_error=NULL,updated_at=? WHERE contest_id=?",
                        command.operationId(), command.version(), payload, now(), contestId);
            }
            var previous = db.queryForList("SELECT DISTINCT problem_id FROM oj_problem_contest_use WHERE contest_id=?", Long.class, contestId);
            var union = java.util.stream.Stream.concat(previous.stream(), command.problemIds().stream()).distinct().sorted().toList();
            var present = new HashSet<Long>();
            for (Long id : union) present.addAll(db.queryForList("SELECT id FROM oj_problem WHERE id=? FOR UPDATE", Long.class, id));
            union.forEach(this::requireNoEvaluationChange);
            String error = null;
            for (Long problemId : command.problemIds().stream().distinct().sorted().toList()) {
                if (command.requirement() == ProblemUseCommand.Requirement.NONE) continue;
                if (!present.contains(problemId)) {
                    error = "CONTEST_PROBLEM_NOT_READY";
                } else {
                    var ready = evaluations.checkForPublication(problemId);
                    if (!ready.usable() || (command.requirement() == ProblemUseCommand.Requirement.PUBLISHABLE && !ready.hiddenCasesReady())) {
                        error = "CONTEST_PROBLEM_NOT_READY";
                    }
                }
            }
            if (error != null) {
                db.update("UPDATE oj_problem_contest_operation SET state='REJECTED',last_error=? WHERE contest_id=?", error, contestId);
                return receipt(command, Outcome.REJECTED, error);
            }
            for (Long problemId : union) {
                db.update("INSERT INTO oj_problem_contest_use (contest_id,problem_id,operation_id,state,contest_status,end_at,problems_public) VALUES (?,?,?,'PENDING',?,?,?)",
                        contestId, problemId, command.operationId(), command.contestStatus(), command.endAt(), command.problemsPublic());
            }
            db.update("UPDATE oj_problem_contest_operation SET state='PREPARED',updated_at=? WHERE contest_id=?", now(), contestId);
            return receipt(command, Outcome.PREPARED, null);
        });
    }

    private Head register(Long contestId, ProblemUseCommand command, String payload) {
        db.update("INSERT INTO oj_problem_contest_operation (contest_id,operation_id,change_version,payload_json,state,updated_at) VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE contest_id=contest_id",
                contestId, command.operationId(), command.version(), payload, "NEW", now());
        return head(contestId);
    }

    private Head head(Long contestId) {
        return db.queryForObject("SELECT operation_id,change_version,payload_json,state,last_error FROM oj_problem_contest_operation WHERE contest_id=? FOR UPDATE",
                (row, index) -> new Head(row.getString(1), row.getLong(2), row.getString(3), row.getString(4), row.getString(5)), contestId);
    }

    public void requireMetadataWritable(Long problemId) {
        try {
            requireNoEvaluationChange(problemId);
            if (!db.queryForList("""
                SELECT contest_id FROM oj_problem_contest_use WHERE problem_id=?
                AND (state='PENDING' OR contest_status='DRAFT' OR (contest_status='PUBLISHED' AND end_at>?)) FOR UPDATE
                """, Long.class, problemId, now()).isEmpty()) {
                throw new BusinessException(409, "该题仍被未结束的竞赛占用，样例、时限、内存与发布状态不可修改");
            }
        } catch (DataAccessException unavailable) {
            throw new BusinessException(503, "PROBLEM_USE_UNAVAILABLE");
        }
    }

    public void requireEvaluationWritable(Long problemId) {
        try {
            requireNoEvaluationChange(problemId);
            if (!db.queryForList("SELECT contest_id FROM oj_problem_contest_use WHERE problem_id=? AND state='PENDING' FOR UPDATE",
                    Long.class, problemId).isEmpty()) throw new BusinessException(409,"PROBLEM_USE_IN_PROGRESS");
        } catch (DataAccessException unavailable) {
            throw new BusinessException(503, "PROBLEM_USE_UNAVAILABLE");
        }
    }

    private void requireNoEvaluationChange(Long problemId) {
        if (!db.queryForList("SELECT id FROM oj_problem_evaluation_change WHERE problem_id=? AND state NOT IN ('APPLIED','FAILED') FOR UPDATE",
                String.class,problemId).isEmpty()) throw new BusinessException(409,"EVALUATION_CHANGE_IN_PROGRESS");
    }

    @Override
    public com.example.pojo.vo.ProblemEvaluationBarrierVO evaluationBarrier(Long contestId) {
        if (contestId == null || contestId <= 0) throw new BusinessException(400, "INVALID_CONTEST_ID");
        return db.queryForObject("""
                SELECT COALESCE(MAX(o.sequence_id),0),
                  COALESCE(SUM(CASE WHEN o.state<>'APPLIED' THEN 1 ELSE 0 END),0)
                FROM oj_problem_evaluation_scope s JOIN oj_problem_evaluation_change o ON o.id=s.operation_id
                WHERE s.contest_id=?
                """, (row, index) -> new com.example.pojo.vo.ProblemEvaluationBarrierVO(row.getLong(1),row.getLong(2)),contestId);
    }

    public Set<Long> hiddenProblemIds(Collection<Long> problemIds) {
        try {
            var result = new HashSet<Long>();
            var named = new NamedParameterJdbcTemplate(db);
            for (var batch : ListUtil.partition(problemIds.stream().distinct().toList(),200)) {
                result.addAll(named.queryForList("""
                        SELECT DISTINCT problem_id FROM oj_problem_contest_use WHERE problem_id IN (:ids)
                        AND (state='PENDING' OR (contest_status='PUBLISHED' AND end_at>:now)
                          OR (contest_status IN ('PUBLISHED','CANCELLED') AND problems_public=0))
                        """, Map.of("ids",batch,"now",now()), Long.class));
            }
            return Set.copyOf(result);
        } catch (DataAccessException unavailable) {
            throw new BusinessException(503, "PROBLEM_USE_UNAVAILABLE");
        }
    }

    @Override
    public ProblemUseReceipt commit(Long contestId, ProblemUseCommand command) {
        return finish(contestId, command, false);
    }

    @Override
    public ProblemUseReceipt abort(Long contestId, ProblemUseCommand command) {
        return finish(contestId, command, true);
    }

    private ProblemUseReceipt finish(Long contestId, ProblemUseCommand command, boolean abort) {
        validate(command);
        return new TransactionTemplate(transactions).execute(ignored -> {
            String payload = json.writeValueAsString(command);
            Head head = register(contestId, command, payload);
            if (head.version() > command.version()) return receipt(command, Outcome.SUPERSEDED, null);
            if (head.version() < command.version()) {
                if (!abort || head.state().equals("PREPARED")) throw new BusinessException(409, "PROBLEM_USE_IN_PROGRESS");
                db.update("UPDATE oj_problem_contest_operation SET operation_id=?,change_version=?,payload_json=?,state='NEW',last_error=NULL,updated_at=? WHERE contest_id=?",
                        command.operationId(), command.version(), payload, now(), contestId);
                head = head(contestId);
            }
            if (!head.operationId().equals(command.operationId()) || !head.payload().equals(payload)) {
                throw new BusinessException(409, "PROBLEM_USE_COMMAND_CONFLICT");
            }
            if (head.state().equals("COMMITTED") || head.state().equals("ABORTED")) {
                return receipt(command, Outcome.valueOf(head.state()), head.error());
            }
            var ids = db.queryForList("SELECT DISTINCT problem_id FROM oj_problem_contest_use WHERE contest_id=? ORDER BY problem_id", Long.class, contestId);
            for (Long id : ids) db.queryForList("SELECT id FROM oj_problem WHERE id=? FOR UPDATE", Long.class, id);
            if (abort) {
                db.update("DELETE FROM oj_problem_contest_use WHERE contest_id=? AND operation_id=? AND state='PENDING'", contestId, command.operationId());
            } else {
                if (!head.state().equals("PREPARED")) throw new BusinessException(409, "PROBLEM_USE_NOT_PREPARED");
                db.update("DELETE FROM oj_problem_contest_use WHERE contest_id=?", contestId);
                for (Long id : command.problemIds()) {
                    db.update("INSERT INTO oj_problem_contest_use (contest_id,problem_id,operation_id,state,contest_status,end_at,problems_public) VALUES (?,?,?,'ACTIVE',?,?,?)",
                            contestId, id, command.operationId(), command.contestStatus(), command.endAt(), command.problemsPublic());
                }
            }
            Outcome outcome = abort ? Outcome.ABORTED : Outcome.COMMITTED;
            db.update("UPDATE oj_problem_contest_operation SET state=?,updated_at=? WHERE contest_id=?", outcome.name(), now(), contestId);
            return receipt(command, outcome, null);
        });
    }

    private ProblemUseReceipt receipt(ProblemUseCommand command, Outcome outcome, String error) {
        return new ProblemUseReceipt(command.operationId(), command.version(), outcome, error);
    }

    private void validate(ProblemUseCommand command) {
        if (command == null || command.problemIds() == null || command.problemIds().size() > 200
                || command.problemIds().stream().anyMatch(id -> id == null || id <= 0)
                || command.problemIds().stream().distinct().count() != command.problemIds().size()
                || command.requirement() == null) throw new BusinessException(400,"INVALID_PROBLEM_USE_COMMAND");
    }

    private LocalDateTime now() { return LocalDateTime.now(clock); }
    private record Head(String operationId, long version, String payload, String state, String error) { }
}
