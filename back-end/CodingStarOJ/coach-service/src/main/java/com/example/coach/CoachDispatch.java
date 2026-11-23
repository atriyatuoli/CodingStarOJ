package com.example.coach;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
@RequiredArgsConstructor
class CoachDispatch {
    private final JdbcTemplate jdbc;

    List<String> pending() {
        return jdbc.queryForList("SELECT id FROM oj_coach_task WHERE status='QUEUED' ORDER BY created_at,id LIMIT 20",String.class);
    }

    void confirmed(String id) {
        jdbc.update("UPDATE oj_coach_task SET status='PUBLISHED' WHERE id=? AND status='QUEUED'",id);
    }

    void received(String id) {
        jdbc.update("UPDATE oj_coach_task SET status='RECEIVED' WHERE id=? AND status IN ('QUEUED','PUBLISHED')",id);
    }
}
