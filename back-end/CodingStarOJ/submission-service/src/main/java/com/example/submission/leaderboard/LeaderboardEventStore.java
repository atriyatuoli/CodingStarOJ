package com.example.submission.leaderboard;

import com.example.common.exception.BusinessException;
import com.example.pojo.submission.LeaderboardEvents;
import com.example.pojo.submission.SubmissionFacts;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/** Facts, sequence and submission writes share one owner transaction. No temporary snapshot cache. */
@Service
@RequiredArgsConstructor
public class LeaderboardEventStore {
    private static final String FACTS = """
            SELECT s.id AS submission_id,s.contest_id,s.user_id,s.problem_id,s.rejudge_round AS evaluation_round,
              s.status,s.verdict,s.score,s.created_at,
              (s.status IN ('WAITING_REJUDGE','WAITING_DISPATCH','RETRY_PENDING','QUEUED','COMPILING','RUNNING')
                OR s.verdict='PENDING' OR EXISTS(SELECT 1 FROM oj_judge_task t WHERE t.submission_id=s.id
                  AND t.evaluation_round=s.rejudge_round AND t.state IN ('WAITING_DISPATCH','READY','RUNNING','RETRY_WAIT')))
                AS evaluation_pending
            FROM oj_submission s WHERE s.contest_id IS NOT NULL AND s.test_submission=0
            """;
    static final RowMapper<LeaderboardEvents.Event> EVENT = (rs, n) -> new LeaderboardEvents.Event(1,
            rs.getString("event_id"),rs.getLong("contest_id"),rs.getString("epoch"),rs.getLong("sequence_no"),
            fact(rs),rs.getTimestamp("occurred_at").toLocalDateTime().toInstant(ZoneOffset.UTC));
    private final JdbcTemplate db;
    private final Clock clock;

    /** Called after the current submission/task write, while its row lock is held. */
    public void append(Long submissionId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Leaderboard event requires the submission transaction");
        }
        var facts=db.query("SELECT * FROM ("+FACTS+") f WHERE submission_id=?",(rs,n)->fact(rs),submissionId);
        if (facts.isEmpty()) return; // Public-library submissions and teacher trials never enter this stream.
        var fact=facts.getFirst();
        db.update("INSERT INTO oj_leaderboard_stream(contest_id,epoch,last_sequence) VALUES(?,?,0) "
                +"ON DUPLICATE KEY UPDATE contest_id=contest_id",fact.contestId(),UUID.randomUUID().toString());
        var stream=db.queryForMap("SELECT epoch,last_sequence FROM oj_leaderboard_stream WHERE contest_id=? FOR UPDATE",fact.contestId());
        long sequence=((Number)stream.get("last_sequence")).longValue()+1;
        String epoch=stream.get("epoch").toString();
        var now=LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);
        db.update("""
                INSERT INTO oj_leaderboard_event(contest_id,sequence_no,event_id,epoch,submission_id,user_id,problem_id,
                evaluation_round,status,verdict,score,created_at,evaluation_pending,occurred_at,next_publish_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP(6))
                """,fact.contestId(),sequence,UUID.randomUUID().toString(),epoch,fact.submissionId(),fact.userId(),fact.problemId(),
                fact.evaluationRound(),fact.status(),fact.verdict(),fact.score(),fact.createdAt(),fact.evaluationPending(),now);
        db.update("UPDATE oj_leaderboard_stream SET last_sequence=? WHERE contest_id=?",sequence,fact.contestId());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LeaderboardEvents.Progress progress(LeaderboardEvents.Query query) {
        var streams=db.queryForList("SELECT epoch,last_sequence FROM oj_leaderboard_stream WHERE contest_id=?",query.contestId());
        var counts=db.queryForMap("""
                SELECT COUNT(*) AS total,COALESCE(SUM(CASE WHEN f.evaluation_pending THEN 1 ELSE 0 END),0) AS pending,
                  COALESCE(SUM(CASE WHEN e.evaluation_round=f.evaluation_round AND e.user_id=f.user_id
                    AND e.problem_id=f.problem_id AND e.created_at=f.created_at AND e.evaluation_pending=f.evaluation_pending
                    AND CAST(e.status AS BINARY(32))=CAST(CASE WHEN f.evaluation_pending THEN 'QUEUED' ELSE f.status END AS BINARY(32))
                    AND CAST(e.verdict AS BINARY(64))=CAST(CASE WHEN f.evaluation_pending THEN 'PENDING' ELSE f.verdict END AS BINARY(64))
                    AND ((f.evaluation_pending AND e.score IS NULL) OR (NOT f.evaluation_pending
                      AND (e.score=f.score OR (e.score IS NULL AND f.score IS NULL)))) THEN 1 ELSE 0 END),0) AS recorded
                FROM (
                """+FACTS+"""
                ) f LEFT JOIN oj_leaderboard_event e ON e.contest_id=f.contest_id AND e.submission_id=f.submission_id
                  AND e.sequence_no=(SELECT MAX(l.sequence_no) FROM oj_leaderboard_event l
                    WHERE l.contest_id=f.contest_id AND l.submission_id=f.submission_id)
                WHERE f.contest_id=? AND f.created_at>=? AND f.created_at<?
                """,query.contestId(),query.startAt(),query.endAt());
        long total=((Number)counts.get("total")).longValue();
        long pending=((Number)counts.get("pending")).longValue();
        return new LeaderboardEvents.Progress(1,query.contestId(),streams.isEmpty()?null:streams.getFirst().get("epoch").toString(),
                streams.isEmpty()?0:((Number)streams.getFirst().get("last_sequence")).longValue(),total,pending,clock.instant(),
                total==((Number)counts.get("recorded")).longValue());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LeaderboardEvents.Page replay(LeaderboardEvents.Replay query) {
        var streams=db.queryForList("SELECT epoch,last_sequence FROM oj_leaderboard_stream WHERE contest_id=?",query.contestId());
        String epoch=streams.isEmpty()?null:streams.getFirst().get("epoch").toString();
        long high=streams.isEmpty()?0:((Number)streams.getFirst().get("last_sequence")).longValue();
        if ((query.epoch()!=null && !query.epoch().equals(epoch)) || query.through()>high) {
            throw new BusinessException(409,"LEADERBOARD_STREAM_CHANGED");
        }
        List<LeaderboardEvents.Event> events=db.query("SELECT * FROM oj_leaderboard_event WHERE contest_id=? "
                +"AND sequence_no>? AND sequence_no<=? ORDER BY sequence_no LIMIT 500",EVENT,query.contestId(),query.after(),query.through());
        long next=events.isEmpty()?query.after():events.getLast().sequence();
        if (next<query.through() && events.size()<500) throw new BusinessException(503,"LEADERBOARD_EVENT_GAP");
        return new LeaderboardEvents.Page(1,query.contestId(),epoch,query.after(),query.through(),next,next==query.through(),events);
    }

    private static SubmissionFacts.Summary fact(ResultSet rs) throws SQLException {
        boolean pending=rs.getBoolean("evaluation_pending");
        Number score=(Number)rs.getObject("score");
        return new SubmissionFacts.Summary(rs.getLong("submission_id"),rs.getLong("user_id"),rs.getLong("problem_id"),
                rs.getLong("contest_id"),pending?"QUEUED":rs.getString("status"),pending?"PENDING":rs.getString("verdict"),
                pending||score==null?null:score.longValue(),rs.getLong("evaluation_round"),rs.getTimestamp("created_at").toLocalDateTime(),pending);
    }
}
