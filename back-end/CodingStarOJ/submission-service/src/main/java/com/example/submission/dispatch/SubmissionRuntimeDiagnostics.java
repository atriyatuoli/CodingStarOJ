package com.example.submission.dispatch;

import com.example.common.runtime.RuntimeDiagnostics;
import com.example.submission.mapper.SubmissionDiagnosticsMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Submission metadata only: no source, input/output, compiler messages or user identities. */
@Component
@RequiredArgsConstructor
public class SubmissionRuntimeDiagnostics implements RuntimeDiagnostics {
    private final SubmissionDiagnosticsMapper diagnostics;

    @Override
    public Map<String, Object> snapshot() {
        var handoff = diagnostics.handoff();
        // MyBatis omits null map values. Keep diagnostic keys stable on an empty queue.
        handoff.putIfAbsent("oldestCreatedAt", null);
        return Map.of("status", "AVAILABLE", "states", diagnostics.states(), "handoff", handoff,
                "events", diagnostics.events(), "expiredLeases", diagnostics.expiredLeases());
    }

    @Override
    public Map<String, Object> task(String id) {
        Long submissionId = null;
        if (id.matches("[0-9]+")) {
            try {
                submissionId = Long.parseLong(id);
            } catch (NumberFormatException invalid) {
                return Map.of("status", "NOT_FOUND");
            }
        }
        var rows = diagnostics.rounds(id, submissionId);
        if (rows.isEmpty()) return Map.of("status", "NOT_FOUND");
        for (var row : rows) {
            row.putIfAbsent("lease_owner", null);
            row.putIfAbsent("lease_until", null);
        }
        return Map.of("status", "FOUND", "rounds", rows,
                "events", diagnostics.taskEvents((String) rows.getFirst().get("id")));
    }
}
