package com.example.problem.ai;

import com.example.problem.ai.task.AiTaskBudgetExceededException;
import java.net.http.HttpRequest;
import java.net.http.HttpHeaders;
import java.util.Map;
import java.util.function.Supplier;

/** Scoped to one synchronous Agent call and always removed before the worker thread is reused. */
public record AiInvocation(String taskId, int attempt, String requestId, long deadlineMs, long endNanos,
                           java.util.List<ProblemStage> stages,
                           java.util.function.BiConsumer<java.util.List<ProblemStage>, String> onProgress,
                           ProblemCheckpoint checkpoint, int modelLimit) {
    public AiInvocation(String taskId, int attempt, String requestId, long deadlineMs, long endNanos) {
        this(taskId, attempt, requestId, deadlineMs, endNanos, new java.util.ArrayList<>(), (rows, data) -> {}, null, 64);
    }
    private static final ThreadLocal<AiInvocation> current = new ThreadLocal<>();

    public static AiInvocation current() { return current.get(); }

    public static <T> T call(AiInvocation invocation, Supplier<T> action) {
        var previous = current.get();
        current.set(invocation);
        try { return action.get(); }
        finally { if (previous == null) current.remove(); else current.set(previous); }
    }

    public long remainingMs() {
        long remaining = (endNanos - System.nanoTime()) / 1_000_000;
        if (remaining <= 0) throw new AiTaskBudgetExceededException("DEADLINE_EXCEEDED");
        return remaining;
    }

    private Map<String, String> headers() {
        return Map.of("X-AI-Protocol", "1", "X-AI-Task", taskId, "X-AI-Attempt", Integer.toString(attempt),
                "X-AI-Request", requestId, "X-AI-Deadline-Ms", Long.toString(deadlineMs));
    }

    public void apply(HttpRequest.Builder builder) {
        headers().forEach(builder::header);
        if (taskId.startsWith("apg_")) {
            builder.header("X-AI-Model-Limit", Integer.toString(modelLimit));
            builder.header("X-AI-Generator", "cpp17-v1");
            builder.header("X-AI-Review", "sandbox-v1");
        }
        if (checkpoint != null) builder.header("X-AI-Checkpoint", "1");
    }

    public void verify(HttpHeaders response) {
        if (!headers().entrySet().stream().allMatch(e -> response.firstValue(e.getKey()).orElse("").equals(e.getValue()))) {
            throw new AiAgentCallException(502, "AI response invocation context does not match", AiAgentCallException.Outcome.UNKNOWN);
        }
    }
}
