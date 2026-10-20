package com.example.judge.api;

import com.example.pojo.enums.Language;

/** Private v1 execution protocol. It deliberately carries no users, contests, or database entities. */
public interface SandboxExecutionService {
    String VERSION = "execution-v1";
    String TOKEN_HEADER = "X-Judge-Token";

    void requireReady();
    Compilation compile(String owner, Language language, String sourceCode);
    RunResult run(String owner, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb);

    record CompileRequest(String owner, Language language, String sourceCode) { }
    record RunRequest(String owner, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) { }

    private static long millisecondsToMicroseconds(long value) {
        return value > Long.MAX_VALUE / 1000 ? Long.MAX_VALUE : value * 1000;
    }

    public record CompiledProgram(Language language, byte[] artifact, String artifactUploadPath) {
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
