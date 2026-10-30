package com.example.submission.dispatch;

import com.example.common.runtime.RuntimeDiagnostics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.Map;

/** Submission metadata only: no source, input/output, compiler messages or user identities. */
@Component
public class SubmissionRuntimeDiagnostics implements RuntimeDiagnostics {
    private final JdbcTemplate db;
    public SubmissionRuntimeDiagnostics(DataSource source) { db = new JdbcTemplate(source); db.setQueryTimeout(2); }

    @Override public Map<String, Object> snapshot() {
        return Map.of("status", "AVAILABLE", "states", db.queryForList("SELECT state,COUNT(*) AS count FROM oj_judge_task GROUP BY state"),
                "handoff", db.queryForMap("SELECT COUNT(*) AS waitingDispatch,MIN(created_at) AS oldestCreatedAt FROM oj_judge_task WHERE state='WAITING_DISPATCH'"),
                "events", db.queryForList("SELECT event_type,COUNT(*) AS count FROM oj_judge_execution_audit GROUP BY event_type"),
                "expiredLeases", db.queryForObject("SELECT COUNT(*) FROM oj_judge_task WHERE state='RUNNING' AND lease_until<=CURRENT_TIMESTAMP", Long.class));
    }

    @Override public Map<String, Object> task(String id) {
        String condition = "id=?";
        Object identity = id;
        if (id.matches("[0-9]+")) {
            try { identity = Long.parseLong(id); condition = "submission_id=?"; }
            catch (NumberFormatException invalid) { return Map.of("status", "NOT_FOUND"); }
        }
        var rows = db.queryForList("""
                SELECT id,submission_id,evaluation_round,state,dispatch_attempts,execution_attempts,fencing_token,
                  lease_owner,lease_until,next_execution_at,created_at,updated_at
                FROM oj_judge_task WHERE
                """ + condition + " ORDER BY evaluation_round DESC LIMIT 20", identity);
        return rows.isEmpty() ? Map.of("status", "NOT_FOUND") : Map.of("status", "FOUND", "rounds", rows,
                "events", db.queryForList("""
                SELECT task_id,evaluation_round,attempt,event_type,created_at FROM oj_judge_execution_audit
                WHERE task_id=? ORDER BY id DESC LIMIT 20
                """, rows.getFirst().get("id")));
    }
}
