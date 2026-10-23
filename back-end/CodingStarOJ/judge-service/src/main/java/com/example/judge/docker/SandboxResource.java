package com.example.judge.docker;

import com.example.judge.api.SandboxExecutionService.ExecutionCall;
import com.example.judge.api.SandboxExecutionService.ExecutionAttempt;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable ownership and expiry evidence persisted by Docker before execution starts. */
record SandboxResource(String id, String scope, ExecutionCall call, long createdAt, long expiresAt) {
    static boolean inScope(JsonNode labels, String scope) {
        return "true".equals(labels.path("codingstaroj.sandbox").asText())
                && "1".equals(labels.path("codingstaroj.resource-version").asText())
                && scope.equals(labels.path("codingstaroj.scope").asText());
    }

    static SandboxResource read(JsonNode labels, String scope) {
        if (!inScope(labels, scope)) throw new IllegalArgumentException("Unowned sandbox resource");
        String id = text(labels, "resource");
        if (!id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid resource id");
        String round = text(labels, "round");
        var attempt = new ExecutionAttempt(text(labels, "task"),
                "none".equals(round) ? null : Long.valueOf(round), text(labels, "attempt"));
        var call = new ExecutionCall(attempt, text(labels, "execution"));
        long createdAt = Long.parseLong(text(labels, "created-at"));
        long expiresAt = Long.parseLong(text(labels, "expires-at"));
        if (createdAt <= 0 || expiresAt <= createdAt) throw new IllegalArgumentException("Invalid resource expiry");
        return new SandboxResource(id, scope, call, createdAt, expiresAt);
    }

    private static String text(JsonNode labels, String key) {
        JsonNode value = labels.path("codingstaroj." + key);
        if (!value.isTextual() || value.asText().isBlank()) throw new IllegalArgumentException("Missing resource evidence");
        return value.asText();
    }

    String name() {
        return "codingstaroj-" + id;
    }

    Map<String, String> labels() {
        var attempt = call.attempt();
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("codingstaroj.sandbox", "true");
        labels.put("codingstaroj.resource-version", "1");
        labels.put("codingstaroj.scope", scope);
        labels.put("codingstaroj.resource", id);
        labels.put("codingstaroj.task", attempt.taskId());
        labels.put("codingstaroj.round", attempt.round() == null ? "none" : attempt.round().toString());
        labels.put("codingstaroj.attempt", attempt.attemptId());
        labels.put("codingstaroj.execution", call.executionId());
        labels.put("codingstaroj.created-at", Long.toString(createdAt));
        labels.put("codingstaroj.expires-at", Long.toString(expiresAt));
        return labels;
    }
}
