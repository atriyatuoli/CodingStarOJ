package com.example.problem.ai.task;

import com.example.common.runtime.RuntimeDiagnostics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.Map;

/** Read only problem-owned metadata. Prompts, task reasons and candidate contents are excluded. */
@Component
public class AiRuntimeDiagnostics implements RuntimeDiagnostics {
    private final JdbcTemplate db;
    public AiRuntimeDiagnostics(DataSource source) { db = new JdbcTemplate(source); db.setQueryTimeout(2); }

    @Override public Map<String, Object> snapshot() {
        return Map.of("status", "AVAILABLE", "states", db.queryForList("""
                SELECT state,COUNT(*) AS count FROM oj_ai_task WHERE kind<>'CONTROL' GROUP BY state
                """), "handoff", db.queryForMap("""
                SELECT COUNT(*) AS waitingDispatch,MIN(created_at) AS oldestCreatedAt
                FROM oj_ai_task WHERE state='WAITING_DISPATCH'
                """), "recovery", db.queryForMap("""
                SELECT COALESCE(SUM(GREATEST(attempts-1,0)),0) AS repeatedClaims,
                  COALESCE(SUM(manual_retries),0) AS manualRetries,
                  COALESCE(SUM(CASE WHEN state='CLAIMED' AND lease_until<=CURRENT_TIMESTAMP THEN 1 ELSE 0 END),0) AS expiredLeases
                FROM oj_ai_task WHERE kind<>'CONTROL'
                """), "stageTimings", db.queryForList("""
                SELECT stage,COUNT(*) AS count,COALESCE(SUM(duration_ms),0) AS totalDurationMs,
                  COALESCE(MAX(duration_ms),0) AS maxDurationMs FROM oj_ai_generation_call GROUP BY stage
                """));
    }

    @Override public Map<String, Object> task(String id) {
        var rows = db.queryForList("""
                SELECT id,kind,state,dispatch_state,dispatch_attempts,attempts,owner,fencing_token,lease_until,
                  deadline_at,spec_calls,generation_calls,repair_calls,last_request_id,root_id,parent_id,retry_id
                FROM oj_ai_task WHERE id=? AND kind<>'CONTROL'
                """, id);
        return rows.isEmpty() ? Map.of("status", "NOT_FOUND") : Map.of("status", "FOUND", "execution", rows.getFirst(),
                "stages", db.queryForList("SELECT stage,duration_ms,created_at FROM oj_ai_generation_call WHERE generation_id=? ORDER BY id DESC LIMIT 20", id));
    }
}
