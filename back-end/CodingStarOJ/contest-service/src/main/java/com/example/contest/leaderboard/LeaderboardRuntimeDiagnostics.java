package com.example.contest.leaderboard;

import com.example.common.runtime.RuntimeDiagnostics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.Map;

@Component
public class LeaderboardRuntimeDiagnostics implements RuntimeDiagnostics {
    private final JdbcTemplate db;
    public LeaderboardRuntimeDiagnostics(DataSource source) { db = new JdbcTemplate(source); db.setQueryTimeout(2); }

    @Override public Map<String, Object> snapshot() {
        return Map.of("status", "AVAILABLE", "projection", db.queryForMap("""
                SELECT COUNT(*) AS contests,
                  COALESCE(SUM(CASE WHEN source_sequence IS NULL THEN 1 ELSE 0 END),0) AS unverified,
                  COALESCE(SUM(GREATEST(source_sequence-applied_sequence,0)),0) AS observedLag,
                  COALESCE(SUM(source_pending),0) AS observedPending,
                  COALESCE(SUM(CASE WHEN rebuilding=1 THEN 1 ELSE 0 END),0) AS rebuilding,
                  COALESCE(SUM(CASE WHEN sync_error=1 THEN 1 ELSE 0 END),0) AS syncErrors,
                  MIN(checked_at) AS oldestCheckAt FROM oj_leaderboard_checkpoint
                """));
    }

    @Override public Map<String, Object> task(String id) {
        long contest;
        try { contest = Long.parseLong(id); } catch (NumberFormatException invalid) { return Map.of("status", "NOT_FOUND"); }
        var rows = db.queryForList("""
                SELECT contest_id,generation,applied_sequence,source_sequence,source_pending,source_complete,
                  rebuilding,sync_error,checked_at,last_event_at FROM oj_leaderboard_checkpoint WHERE contest_id=?
                """, contest);
        return rows.isEmpty() ? Map.of("status", "NOT_FOUND") : Map.of("status", "FOUND", "projection", rows.getFirst());
    }
}
