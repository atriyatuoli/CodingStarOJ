package com.example.contest.leaderboard;

import com.example.pojo.submission.SubmissionFacts;
import com.example.pojo.submission.LeaderboardEvents;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

@Service
public class LeaderboardProjectionStore {
    private final JdbcTemplate db;
    private final TransactionTemplate reads;
    private final TransactionTemplate writes;

    public LeaderboardProjectionStore(JdbcTemplate db,PlatformTransactionManager manager) {
        this.db=db;
        reads=new TransactionTemplate(manager);
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        writes=new TransactionTemplate(manager);
        writes.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public record Snapshot(String epoch,long applied,long generation,boolean rebuilding,Instant lastEventAt,
                           List<SubmissionFacts.Summary> rows) { }

    /** The inbox, current facts and contiguous checkpoint commit before the delivery is acknowledged. */
    public boolean apply(LeaderboardEvents.Event event,String hash,Long expectedGeneration) {
        return Boolean.TRUE.equals(writes.execute(status -> {
            ensure(event.contestId());
            var head=db.queryForMap("SELECT * FROM oj_leaderboard_checkpoint WHERE contest_id=? FOR UPDATE",event.contestId());
            if(expectedGeneration!=null && expectedGeneration!=((Number)head.get("generation")).longValue()) return false;
            if(head.get("epoch")!=null && !head.get("epoch").equals(event.epoch())) {
                throw new IllegalArgumentException("Leaderboard epoch requires a verified rebuild");
            }
            var inbox=db.queryForList("SELECT event_id,payload_hash FROM oj_leaderboard_inbox WHERE contest_id=? AND sequence_no=?",
                    event.contestId(),event.sequence());
            if(!inbox.isEmpty()) {
                if(!event.eventId().equals(inbox.getFirst().get("event_id")) || !hash.equals(inbox.getFirst().get("payload_hash"))) {
                    throw new IllegalArgumentException("Conflicting leaderboard event identity");
                }
            } else {
                var fact=event.fact();
                var previous=db.queryForList("SELECT * FROM oj_leaderboard_projection WHERE contest_id=? AND submission_id=?",
                        event.contestId(),fact.submissionId());
                if(!previous.isEmpty()) {
                    var row=previous.getFirst();
                    if(((Number)row.get("user_id")).longValue()!=fact.userId() || ((Number)row.get("problem_id")).longValue()!=fact.problemId()
                            || !dateTime(row.get("created_at")).equals(fact.createdAt())) {
                        throw new IllegalArgumentException("Conflicting leaderboard submission identity");
                    }
                    if(event.sequence()>((Number)row.get("sequence_no")).longValue()
                            && fact.evaluationRound()>=((Number)row.get("evaluation_round")).longValue()) {
                        db.update("""
                                UPDATE oj_leaderboard_projection SET sequence_no=?,evaluation_round=?,status=?,verdict=?,score=?,evaluation_pending=?
                                WHERE contest_id=? AND submission_id=?
                                """,event.sequence(),fact.evaluationRound(),fact.status(),fact.verdict(),fact.score(),fact.evaluationPending(),
                                event.contestId(),fact.submissionId());
                    }
                } else {
                    db.update("""
                            INSERT INTO oj_leaderboard_projection(contest_id,submission_id,user_id,problem_id,evaluation_round,sequence_no,
                            status,verdict,score,created_at,evaluation_pending) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                            """,event.contestId(),fact.submissionId(),fact.userId(),fact.problemId(),fact.evaluationRound(),event.sequence(),
                            fact.status(),fact.verdict(),fact.score(),fact.createdAt(),fact.evaluationPending());
                }
                db.update("INSERT INTO oj_leaderboard_inbox(contest_id,sequence_no,event_id,payload_hash) VALUES(?,?,?,?)",
                        event.contestId(),event.sequence(),event.eventId(),hash);
            }
            long applied=((Number)head.get("applied_sequence")).longValue();
            for(long next:db.queryForList("SELECT sequence_no FROM oj_leaderboard_inbox WHERE contest_id=? AND sequence_no>? ORDER BY sequence_no LIMIT 1000",
                    Long.class,event.contestId(),applied)) {
                if(next!=applied+1) break;
                applied=next;
            }
            var occurred=java.time.LocalDateTime.ofInstant(event.occurredAt(),ZoneOffset.UTC);
            db.update("""
                    UPDATE oj_leaderboard_checkpoint SET epoch=?,applied_sequence=?,highest_sequence=GREATEST(highest_sequence,?),
                    last_event_at=CASE WHEN last_event_at IS NULL OR last_event_at<? THEN ? ELSE last_event_at END WHERE contest_id=?
                    """,event.epoch(),applied,event.sequence(),occurred,occurred,event.contestId());
            return true;
        }));
    }

    private void ensure(Long contestId) {
        db.update("INSERT INTO oj_leaderboard_checkpoint(contest_id) VALUES(?) ON DUPLICATE KEY UPDATE contest_id=contest_id",contestId);
    }

    public record Cursor(String epoch,long applied,long generation) { }

    public Cursor cursor(Long contestId) {
        var heads=db.queryForList("SELECT epoch,applied_sequence,generation FROM oj_leaderboard_checkpoint WHERE contest_id=?",contestId);
        if(heads.isEmpty()) return new Cursor(null,0,0);
        var head=heads.getFirst();
        return new Cursor((String)head.get("epoch"),((Number)head.get("applied_sequence")).longValue(),((Number)head.get("generation")).longValue());
    }

    public void observed(LeaderboardEvents.Progress progress,long generation) {
        writes.executeWithoutResult(status -> {
            ensure(progress.contestId());
            db.update("""
                    UPDATE oj_leaderboard_checkpoint SET source_sequence=?,source_pending=?,source_total=?,source_complete=?,checked_at=?,
                    sync_error=0,rebuilding=CASE WHEN applied_sequence=? AND ? THEN 0 ELSE rebuilding END
                    WHERE contest_id=? AND generation=? AND (epoch=? OR epoch IS NULL)
                    """,progress.sequence(),progress.pendingCount(),progress.totalSubmissions(),progress.complete(),
                    java.time.LocalDateTime.ofInstant(progress.observedAt(),ZoneOffset.UTC),progress.sequence(),progress.complete(),
                    progress.contestId(),generation,progress.epoch());
        });
    }

    public void unavailable(Long contestId) {
        db.update("UPDATE oj_leaderboard_checkpoint SET sync_error=1 WHERE contest_id=?",contestId);
    }

    /** Clears only the reconstructable contest read model; generation fences any in-flight replay. */
    public com.example.pojo.vo.LeaderboardRebuildVO rebuild(LeaderboardEvents.Progress progress,
            com.example.pojo.dto.LeaderboardRebuildDTO request) {
        return writes.execute(status -> {
            ensure(progress.contestId());
            var head=db.queryForMap("SELECT * FROM oj_leaderboard_checkpoint WHERE contest_id=? FOR UPDATE",progress.contestId());
            var receipt=replayed(progress.contestId(),request);
            if(receipt!=null) return receipt;
            long generation=((Number)head.get("generation")).longValue();
            if(generation!=request.expectedGeneration()) throw new com.example.common.exception.BusinessException(409,"LEADERBOARD_REBUILD_STALE");
            db.update("DELETE FROM oj_leaderboard_projection WHERE contest_id=?",progress.contestId());
            db.update("DELETE FROM oj_leaderboard_inbox WHERE contest_id=?",progress.contestId());
            db.update("""
                    UPDATE oj_leaderboard_checkpoint SET epoch=?,applied_sequence=0,highest_sequence=0,generation=?,rebuilding=1,
                    last_event_at=NULL,source_sequence=?,source_pending=?,source_total=?,
                    source_complete=?,checked_at=?,sync_error=0 WHERE contest_id=?
                    """,progress.epoch(),generation+1,progress.sequence(),progress.pendingCount(),
                    progress.totalSubmissions(),progress.complete(),java.time.LocalDateTime.ofInstant(progress.observedAt(),ZoneOffset.UTC),progress.contestId());
            db.update("""
                    INSERT INTO oj_leaderboard_rebuild(contest_id,request_id,expected_generation,generation,target_sequence,created_at)
                    VALUES(?,?,?,?,?,CURRENT_TIMESTAMP(6))
                    """,progress.contestId(),request.requestId().toString(),request.expectedGeneration(),generation+1,progress.sequence());
            return new com.example.pojo.vo.LeaderboardRebuildVO(request.requestId().toString(),generation+1,progress.sequence());
        });
    }

    public com.example.pojo.vo.LeaderboardRebuildVO replayed(Long contestId,com.example.pojo.dto.LeaderboardRebuildDTO request) {
        var receipts=db.queryForList("SELECT * FROM oj_leaderboard_rebuild WHERE contest_id=? AND request_id=?",contestId,request.requestId().toString());
        if(receipts.isEmpty()) return null;
        var receipt=receipts.getFirst();
        if(request.expectedGeneration()!=((Number)receipt.get("expected_generation")).longValue()) {
            throw new com.example.common.exception.BusinessException(409,"LEADERBOARD_REBUILD_REQUEST_CONFLICT");
        }
        return new com.example.pojo.vo.LeaderboardRebuildVO(request.requestId().toString(),
                ((Number)receipt.get("generation")).longValue(),((Number)receipt.get("target_sequence")).longValue());
    }

    public Snapshot snapshot(LeaderboardEvents.Query query) {
        return reads.execute(status -> {
            var heads=db.queryForList("SELECT * FROM oj_leaderboard_checkpoint WHERE contest_id=?",query.contestId());
            var rows=db.query("""
                    SELECT * FROM oj_leaderboard_projection WHERE contest_id=? AND created_at>=? AND created_at<?
                    ORDER BY created_at,submission_id LIMIT 10001
                    """,(rs,n)->new SubmissionFacts.Summary(rs.getLong("submission_id"),rs.getLong("user_id"),rs.getLong("problem_id"),
                    rs.getLong("contest_id"),rs.getString("status"),rs.getString("verdict"),rs.getObject("score",Long.class),
                    rs.getLong("evaluation_round"),rs.getTimestamp("created_at").toLocalDateTime(),rs.getBoolean("evaluation_pending")),
                    query.contestId(),query.startAt(),query.endAt());
            if(rows.size()>SubmissionFacts.MAX_CONTEST_ROWS) throw new com.example.common.exception.BusinessException(503,"LEADERBOARD_CAPACITY_EXCEEDED");
            if(heads.isEmpty()) return new Snapshot(null,0,0,false,null,rows);
            var head=heads.getFirst();
            var last=dateTime(head.get("last_event_at"));
            return new Snapshot((String)head.get("epoch"),((Number)head.get("applied_sequence")).longValue(),
                    ((Number)head.get("generation")).longValue(),Boolean.TRUE.equals(head.get("rebuilding"))
                    || (head.get("rebuilding") instanceof Number value && value.intValue()!=0),
                    last==null?null:last.toInstant(ZoneOffset.UTC),rows);
        });
    }

    private static java.time.LocalDateTime dateTime(Object value) {
        // Connector/J exposes DATETIME as LocalDateTime; H2 exposes Timestamp.
        return value instanceof java.sql.Timestamp timestamp?timestamp.toLocalDateTime():(java.time.LocalDateTime)value;
    }
}
