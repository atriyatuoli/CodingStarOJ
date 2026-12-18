package com.example.pojo.vo;

/** One immutable stage event. Timestamps are UTC epoch milliseconds. */
public record AiProblemStageVO(int sequence, int attempt, String stage, String status,
                               long startedMs, long durationMs, String rule, Integer sample,
                               Integer line, Integer expectedTokens, Integer actualTokens, Quality quality,
                               java.util.List<String> repairTargets) {
    public record Quality(int round, int completed, int total) {}

    public AiProblemStageVO(int sequence, int attempt, String stage, String status,
                            long startedMs, long durationMs, String rule, Integer sample,
                            Integer line, Integer expectedTokens, Integer actualTokens) {
        this(sequence, attempt, stage, status, startedMs, durationMs, rule, sample, line, expectedTokens, actualTokens, null, null);
    }
}
