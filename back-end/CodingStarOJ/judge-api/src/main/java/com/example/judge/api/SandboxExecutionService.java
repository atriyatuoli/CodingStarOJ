package com.example.judge.api;

import com.example.pojo.enums.Language;
import java.util.UUID;

/** Private execution protocols. Correlation does not imply idempotent or exactly-once execution. */
public interface SandboxExecutionService {
    String VERSION = "execution-v1";
    String CURRENT_VERSION = "execution-v2";
    String TOKEN_HEADER = "X-Judge-Token";
    String WORKLOAD_HEADER = "X-Judge-Workload";
    String COACH_WORKLOAD = "coach";
    String SELF_RUN_WORKLOAD = "self-run";
    String SELF_RUN_TASK_PREFIX = "selfrun-";
    String CONTAINER_LIMIT_METRICS = "container-limit-v1";

    void requireReady();
    Compilation compile(String owner, Language language, String sourceCode);
    RunResult run(String owner, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb);

    default Compilation compile(ExecutionAttempt attempt, Language language, String sourceCode) {
        return compile(attempt.taskId(), language, sourceCode);
    }

    default RunResult run(ExecutionAttempt attempt, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        return run(attempt.taskId(), program, input, timeLimitMs, memoryLimitMb);
    }

    /** Executor-side adaptation retains the exact HTTP call on durable execution resources. */
    default Compilation compile(ExecutionCall call, Language language, String sourceCode) {
        return compile("exec-" + call.executionId(), language, sourceCode);
    }

    default RunResult run(ExecutionCall call, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        return run("exec-" + call.executionId(), program, input, timeLimitMs, memoryLimitMb);
    }

    /** Round is absent for AI/reference verification; attemptId is not a model-call audit counter. */
    record ExecutionAttempt(String taskId, Long round, String attemptId) {
        public ExecutionAttempt {
            if (!safeId(taskId) || !safeId(attemptId) || (round != null && round < 0)) {
                throw new IllegalArgumentException("Invalid execution correlation");
            }
        }

        public static ExecutionAttempt verification(String taskId) {
            return new ExecutionAttempt(taskId, null, UUID.randomUUID().toString());
        }
    }

    /** Unique per HTTP operation, even when compile and multiple runs share one business attempt. */
    record ExecutionCall(ExecutionAttempt attempt, String executionId) {
        public ExecutionCall {
            if (attempt == null || executionId == null
                    || !executionId.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) {
                throw new IllegalArgumentException("Invalid execution correlation");
            }
        }
    }

    private static boolean safeId(String value) {
        return value != null && value.matches("[A-Za-z0-9_.-]{1,160}");
    }

    record CompileRequestV2(ExecutionCall call, Language language, String sourceCode) { }
    record RunRequestV2(ExecutionCall call, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) { }
    record ExecutionResponse<T>(ExecutionCall call, T result) { }

    record CompileRequest(String owner, Language language, String sourceCode) { }
    record RunRequest(String owner, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) { }

    private static long millisecondsToMicroseconds(long value) {
        return value > Long.MAX_VALUE / 1000 ? Long.MAX_VALUE : value * 1000;
    }

    public record CompiledProgram(Language language, byte[] artifact, String artifactUploadPath) {
        public static String uploadPathFor(Language language) {
            return switch (language) {
                case CPP17, C17, PYTHON3 -> "/work";
                case JAVA21 -> "/";
            };
        }

        public CompiledProgram {
            artifact = artifact.clone();
        }
    }

    public record Compilation(
            boolean success,
            CompiledProgram program,
            String diagnostics,
            String message
    ) {
    }

    public record RunResult(
            boolean timedOut,
            boolean memoryExceeded,
            boolean outputExceeded,
            int exitCode,
            int signal,
            long timeMs,
            long memoryKb,
            String stdout,
            String stderr,
            boolean trustedMetrics,
            long timeUs,
            long cpuTimeUs,
            long wallTimeUs,
            long rawMemoryKb,
            long memoryBaselineKb,
            String metricsVersion
    ) {
        /** Compatibility constructor for focused service tests that do not exercise metric parsing. */
        public RunResult(
                boolean timedOut,
                boolean memoryExceeded,
                boolean outputExceeded,
                int exitCode,
                int signal,
                long timeMs,
                long memoryKb,
                String stdout,
                String stderr,
                boolean trustedMetrics
        ) {
            this(
                    timedOut,
                    memoryExceeded,
                    outputExceeded,
                    exitCode,
                    signal,
                    timeMs,
                    memoryKb,
                    stdout,
                    stderr,
                    trustedMetrics,
                    millisecondsToMicroseconds(Math.max(0, timeMs)),
                    millisecondsToMicroseconds(Math.max(0, timeMs)),
                    millisecondsToMicroseconds(Math.max(0, timeMs)),
                    Math.max(0, memoryKb),
                    0,
                    "test-fixture"
            );
        }
    }

}
