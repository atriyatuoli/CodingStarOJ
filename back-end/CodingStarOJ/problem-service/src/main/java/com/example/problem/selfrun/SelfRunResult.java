package com.example.problem.selfrun;

public record SelfRunResult(String runId, String status, String stdout, String stderr,
                            String diagnostics, Long timeMs, Long memoryKb) {
}
