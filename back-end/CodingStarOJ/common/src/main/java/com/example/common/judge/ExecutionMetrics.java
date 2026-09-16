package com.example.common.judge;

public record ExecutionMetrics(long elapsedMs, long maxRssKb, int exitCode) {
}
