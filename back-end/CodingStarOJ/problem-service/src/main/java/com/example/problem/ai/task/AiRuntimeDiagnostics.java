package com.example.problem.ai.task;

import com.example.common.runtime.RuntimeDiagnostics;
import com.example.problem.mapper.AiRuntimeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Read only problem-owned metadata. Prompts, task reasons and candidate contents are excluded. */
@Component
@RequiredArgsConstructor
public class AiRuntimeDiagnostics implements RuntimeDiagnostics {
    private final AiRuntimeMapper runtime;

    @Override
    public Map<String, Object> snapshot() {
        var handoff = runtime.handoff();
        // MyBatis skips null columns in maps. Keep the diagnostic contract even for an empty queue.
        handoff.putIfAbsent("oldestCreatedAt", null);
        return Map.of("status", "AVAILABLE", "states", runtime.states(), "handoff", handoff,
                "recovery", runtime.recovery(), "stageTimings", runtime.stageTimings());
    }

    @Override
    public Map<String, Object> task(String id) {
        var execution = runtime.execution(id);
        if (execution == null) return Map.of("status", "NOT_FOUND");
        execution.putIfAbsent("owner", null);
        execution.putIfAbsent("lease_until", null);
        execution.putIfAbsent("deadline_at", null);
        execution.putIfAbsent("last_request_id", null);
        execution.putIfAbsent("root_id", null);
        execution.putIfAbsent("parent_id", null);
        execution.putIfAbsent("retry_id", null);
        var stages = runtime.stages(id);
        stages.forEach(row -> row.putIfAbsent("duration_ms", null));
        return Map.of("status", "FOUND", "execution", execution, "stages", stages);
    }
}
