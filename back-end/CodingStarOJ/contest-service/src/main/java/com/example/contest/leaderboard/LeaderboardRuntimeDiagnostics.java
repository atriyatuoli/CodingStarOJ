package com.example.contest.leaderboard;

import com.example.common.runtime.RuntimeDiagnostics;
import com.example.contest.mapper.LeaderboardDiagnosticsMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@RequiredArgsConstructor
public class LeaderboardRuntimeDiagnostics implements RuntimeDiagnostics {
    private final LeaderboardDiagnosticsMapper diagnostics;

    @Override
    public Map<String, Object> snapshot() {
        var summary = diagnostics.summary();
        summary.putIfAbsent("oldestCheckAt", null);
        return Map.of("status", "AVAILABLE", "projection", summary);
    }

    @Override
    public Map<String, Object> task(String id) {
        long contest;
        try {
            contest = Long.parseLong(id);
        } catch (NumberFormatException invalid) {
            return Map.of("status", "NOT_FOUND");
        }
        var row = diagnostics.checkpoint(contest);
        if (row == null) return Map.of("status", "NOT_FOUND");
        // MyBatis omits null columns by default. Preserve the operator endpoint's unverified fields.
        row.putIfAbsent("source_sequence", null);
        row.putIfAbsent("source_pending", null);
        row.putIfAbsent("checked_at", null);
        row.putIfAbsent("last_event_at", null);
        return Map.of("status", "FOUND", "projection", row);
    }
}
