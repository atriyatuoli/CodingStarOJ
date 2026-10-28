package com.example.submission.service;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.enums.EvaluationScoringPolicy;
import com.example.pojo.submission.EvaluationChangeCommand;
import com.example.pojo.submission.EvaluationChangeReceipt;
import com.example.submission.dispatch.JudgeDispatchProperties;
import com.example.submission.mapper.JudgeTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

/** Owner-only transactions; immutable problem data is checked before opening a transaction. */
@Service
@RequiredArgsConstructor
public class SubmissionEvaluationChanges {
    private final JdbcTemplate db;
    private final PlatformTransactionManager manager;
    private final ProblemEvaluationDirectory evaluations;
    private final JudgeTaskMapper tasks;
    private final JudgeDispatchProperties properties;
    private final ObjectMapper json;
    private final com.example.submission.leaderboard.LeaderboardEventStore leaderboard;

    public EvaluationChangeReceipt prepare(EvaluationChangeCommand command) {
        if (find(command.requestId()).isEmpty()) {
            var version=evaluations.getEvaluation(command.evaluationVersion());
            if (!command.problemId().equals(version.data().problem().problemId())) {
                throw new BusinessException(409,"REJUDGE_PROBLEM_MISMATCH");
            }
        }
        return transaction().execute(status -> {
            tasks.lockAdmission();
            var stored=find(command.requestId());
            String payload=json.writeValueAsString(command);
            if (!stored.isEmpty() && !payload.equals(stored.getFirst().get("command_json"))) {
                throw new BusinessException(409,"REJUDGE_REQUEST_CONFLICT");
            }
            var head=latest(command.contestId(),command.problemId());
            if (head!=null) {
                if (head.sequence()>command.changeSequence()) return superseded(command.requestId());
                if (head.sequence()==command.changeSequence() && !head.id().equals(command.requestId())) {
                    throw new BusinessException(409,"REJUDGE_SEQUENCE_CONFLICT");
                }
                if (head.sequence()<command.changeSequence() && !head.state().equals("ACTIVE")) {
                    throw new BusinessException(409,"REJUDGE_IN_PROGRESS");
                }
            }
            if (stored.isEmpty()) {
                Long upper=db.queryForObject("SELECT COALESCE(MAX(id),0) FROM oj_submission WHERE contest_id=? AND problem_id=?",
                        Long.class,command.contestId(),command.problemId());
                db.update("""
                        INSERT INTO oj_submission_evaluation_change
                        (id,contest_id,problem_id,change_sequence,command_json,state,last_submission_id,created_at,updated_at)
                        VALUES (?,?,?,?,?,'PREPARING',?,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))
                        """,command.requestId(),command.contestId(),command.problemId(),command.changeSequence(),payload,upper);
                stored=find(command.requestId());
            }
            var row=stored.getFirst();
            if (!"PREPARING".equals(row.get("state"))) return receipt(command.requestId());
            long cursor=((Number)row.get("cursor_submission_id")).longValue();
            long upper=((Number)row.get("last_submission_id")).longValue();
            var ids=db.queryForList("SELECT id FROM oj_submission WHERE contest_id=? AND problem_id=? AND id>? AND id<=? ORDER BY id LIMIT ?",
                    Long.class,command.contestId(),command.problemId(),cursor,upper,properties.getBatchSize());
            // Lock the complete batch before taking its shared contest event-stream lock.
            // A finishing execution must never hold a later task while waiting for this stream.
            for(Long id:ids) {
                db.queryForList("SELECT id FROM oj_judge_task WHERE submission_id=? ORDER BY id FOR UPDATE",String.class,id);
                db.queryForList("SELECT id FROM oj_submission WHERE id=? FOR UPDATE",Long.class,id);
            }
            for (Long id:ids) {
                // Execution also locks task before submission. Keep that order during round replacement.
                db.queryForList("SELECT id FROM oj_judge_task WHERE submission_id=? ORDER BY id FOR UPDATE",String.class,id);
                Long round=db.queryForObject("SELECT rejudge_round FROM oj_submission WHERE id=? FOR UPDATE",Long.class,id);
                db.update("""
                        UPDATE oj_submission SET rejudge_round=?,evaluation_version=?,evaluation_scoring_policy=?,evaluation_problem_score=?,
                        status='WAITING_REJUDGE',verdict='PENDING',score=NULL,score_computed_at=NULL,started_at=NULL,finished_at=NULL,
                        runtime_message=NULL,compile_output=NULL WHERE id=?
                        """,round+1,command.evaluationVersion(),EvaluationScoringPolicy.forContest(command.scoringMode()).name(),command.problemScore(),id);
                db.update("UPDATE oj_judge_task SET state='DONE',lease_owner=NULL,lease_until=NULL,updated_at=CURRENT_TIMESTAMP(6) WHERE submission_id=? AND evaluation_round<=?",id,round);
                db.update("DELETE FROM oj_submission_case WHERE submission_id=?",id);
                db.update("INSERT INTO oj_submission_evaluation_member VALUES (?,?,?)",command.requestId(),id,round+1);
                leaderboard.append(id);
                cursor=id;
            }
            if (ids.size()<properties.getBatchSize()) cursor=upper;
            db.update("UPDATE oj_submission_evaluation_change SET cursor_submission_id=?,state=?,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?",
                    cursor,cursor>=upper ? "PREPARED" : "PREPARING",command.requestId());
            return receipt(command.requestId());
        });
    }

    public EvaluationChangeReceipt receipt(String requestId) {
        var rows=find(requestId);
        if (rows.isEmpty()) throw new BusinessException(404,"REJUDGE_REQUEST_NOT_FOUND");
        var progress=db.queryForMap("""
                SELECT COUNT(*) AS total,
                  COALESCE(SUM(CASE WHEN s.rejudge_round=m.evaluation_round AND s.status IN ('FINISHED','FAILED') THEN 1 ELSE 0 END),0) AS completed,
                  COALESCE(SUM(CASE WHEN s.rejudge_round>m.evaluation_round THEN 1 ELSE 0 END),0) AS superseded
                FROM oj_submission_evaluation_member m LEFT JOIN oj_submission s ON s.id=m.submission_id WHERE m.request_id=?
                """,requestId);
        long total=((Number)progress.get("total")).longValue();
        long completed=((Number)progress.get("completed")).longValue();
        long superseded=((Number)progress.get("superseded")).longValue();
        String state=rows.getFirst().get("state").toString();
        return new EvaluationChangeReceipt(requestId,state.equals("ACTIVE") ? "COMMITTED" : state,total,completed,superseded,total-completed-superseded);
    }

    public EvaluationChangeReceipt status(EvaluationChangeCommand command) {
        var found=find(command.requestId());
        if (found.isEmpty()) throw new BusinessException(404,"REJUDGE_REQUEST_NOT_FOUND");
        if (!json.writeValueAsString(command).equals(found.getFirst().get("command_json"))) {
            throw new BusinessException(409,"REJUDGE_REQUEST_CONFLICT");
        }
        return receipt(command.requestId());
    }

    public EvaluationChangeReceipt commit(EvaluationChangeCommand command) {
        return transaction().execute(status -> {
            tasks.lockAdmission();
            var found=find(command.requestId());
            if (found.isEmpty()) throw new BusinessException(409,"REJUDGE_NOT_PREPARED");
            var row=found.getFirst();
            if (!json.writeValueAsString(command).equals(row.get("command_json"))) {
                throw new BusinessException(409,"REJUDGE_REQUEST_CONFLICT");
            }
            var head=latest(command.contestId(),command.problemId());
            if (head!=null && head.sequence()>command.changeSequence()) return superseded(command.requestId());
            if (row.get("state").equals("PREPARING")) throw new BusinessException(409,"REJUDGE_NOT_PREPARED");
            db.update("UPDATE oj_submission_evaluation_change SET state='ACTIVE',updated_at=CURRENT_TIMESTAMP(6) WHERE id=?",command.requestId());
            activate(command.requestId());
            return receipt(command.requestId());
        });
    }

    /** Submission-owned recovery: after commit, progress never depends on the source staying alive. */
    public void activateDue() {
        var ids=db.queryForList("""
                SELECT o.id FROM oj_submission_evaluation_change o WHERE o.state='ACTIVE'
                AND NOT EXISTS(SELECT 1 FROM oj_submission_evaluation_change n WHERE n.contest_id=o.contest_id
                  AND n.problem_id=o.problem_id AND n.change_sequence>o.change_sequence)
                AND EXISTS(SELECT 1 FROM oj_submission_evaluation_member m JOIN oj_submission s ON s.id=m.submission_id
                  AND s.rejudge_round=m.evaluation_round WHERE m.request_id=o.id AND s.status='WAITING_REJUDGE')
                ORDER BY o.change_sequence LIMIT ?
                """,String.class,properties.getBatchSize());
        for (String id:ids) transaction().executeWithoutResult(status -> {
            tasks.lockAdmission();
            var row=find(id).getFirst();
            var head=latest(((Number)row.get("contest_id")).longValue(),((Number)row.get("problem_id")).longValue());
            if (head!=null && head.id().equals(id) && head.state().equals("ACTIVE")) activate(id);
        });
    }

    /** Caller holds the admission lock, so a capture and an incoming prepare cannot cross unnoticed. */
    public void bindAdmission(com.example.pojo.entity.SubmissionEntity submission) {
        if (submission.getContestId()==null) return;
        var rows=db.queryForList("""
                SELECT * FROM oj_submission_evaluation_change WHERE contest_id=? AND problem_id=?
                ORDER BY change_sequence DESC LIMIT 1
                """,submission.getContestId(),submission.getProblemId());
        if (rows.isEmpty()) return;
        var row=rows.getFirst();
        long sequence=((Number)row.get("change_sequence")).longValue();
        if (sequence<submission.getEvaluationCaptureSequence()) return;
        if (sequence>submission.getEvaluationCaptureSequence()) {
            var command=json.readValue(row.get("command_json").toString(),EvaluationChangeCommand.class);
            submission.setEvaluationVersion(command.evaluationVersion());
        }
        // Admission owns scoring. An older DRAFT change must not overwrite later contest points.
        if (!row.get("state").equals("ACTIVE")) submission.setStatus("WAITING_REJUDGE");
    }

    public void recordAdmission(com.example.pojo.entity.SubmissionEntity submission) {
        if (!"WAITING_REJUDGE".equals(submission.getStatus())) return;
        String requestId=db.queryForObject("""
                SELECT id FROM oj_submission_evaluation_change WHERE contest_id=? AND problem_id=?
                ORDER BY change_sequence DESC LIMIT 1
                """,String.class,submission.getContestId(),submission.getProblemId());
        db.update("INSERT INTO oj_submission_evaluation_member VALUES (?,?,?)",requestId,submission.getId(),submission.getRejudgeRound());
    }

    private void activate(String requestId) {
        int available=properties.getMaxPending()-db.queryForList("""
                SELECT id FROM oj_submission WHERE status IN ('WAITING_DISPATCH','RETRY_PENDING','QUEUED','COMPILING','RUNNING')
                ORDER BY id LIMIT ? FOR UPDATE
                """,Long.class,properties.getMaxPending()).size();
        if (available<=0) return;
        var waiting=db.queryForList("""
                SELECT s.id,s.rejudge_round FROM oj_submission s
                JOIN oj_submission_evaluation_member m ON m.submission_id=s.id AND m.evaluation_round=s.rejudge_round
                WHERE m.request_id=? AND s.status='WAITING_REJUDGE' ORDER BY s.id LIMIT ? FOR UPDATE
                """,requestId,Math.min(available,properties.getBatchSize()));
        for (var row:waiting) {
            Long id=((Number)row.get("id")).longValue();
            long round=((Number)row.get("rejudge_round")).longValue();
            if (db.update("UPDATE oj_submission SET status='WAITING_DISPATCH' WHERE id=? AND rejudge_round=? AND status='WAITING_REJUDGE'",id,round)!=1
                    || tasks.insertPending(UUID.randomUUID().toString(),id,round)!=1) {
                throw new BusinessException(503,"REJUDGE_DISPATCH_UNAVAILABLE");
            }
        }
    }

    private java.util.List<Map<String,Object>> find(String requestId) {
        return db.queryForList("SELECT * FROM oj_submission_evaluation_change WHERE id=?",requestId);
    }

    private Head latest(Long contestId,Long problemId) {
        var rows=db.query("SELECT id,change_sequence,state FROM oj_submission_evaluation_change WHERE contest_id=? AND problem_id=? ORDER BY change_sequence DESC LIMIT 1",
                (row,index) -> new Head(row.getString(1),row.getLong(2),row.getString(3)),contestId,problemId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private EvaluationChangeReceipt superseded(String id) {
        if (find(id).isEmpty()) return new EvaluationChangeReceipt(id,"SUPERSEDED",0,0,0,0);
        var current=receipt(id);
        return new EvaluationChangeReceipt(id,"SUPERSEDED",current.total(),current.completed(),current.superseded(),current.pending());
    }

    private record Head(String id,long sequence,String state) { }

    private TransactionTemplate transaction() {
        var transaction=new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(10);
        return transaction;
    }
}
