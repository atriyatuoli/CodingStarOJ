package com.example.pojo.vo;

import java.time.LocalDateTime;

/** Owner-visible business attempts; model audit attempts remain a separate protocol field. */
public record AiTaskExecutionVO(String rootGenerationId, String parentGenerationId, String retryGenerationId,
                                int manualRetries, int maxManualRetries, int dispatchAttempts, int claimAttempts,
                                int specCalls, int generationCalls, int repairCalls, LocalDateTime deadlineAt, long remainingMs,
                                long elapsedMs, String retryReason, String lastRequestId) { }
