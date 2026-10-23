package com.example.pojo.vo;

import com.example.pojo.enums.JudgeTaskState;
import java.time.LocalDateTime;
import java.util.List;

public record SubmissionExecutionVO(JudgeTaskState state, long evaluationRound, long attempt,
                                    int executionAttempts, int cycleAttempts, int maxAttempts,
                                    LocalDateTime nextRetryAt, Long retryAfterMs, String failureCode, boolean teacherRetryAllowed,
                                    List<Audit> audit) {
    public record Audit(long attempt, String event, String reason, Long actorId, LocalDateTime createdAt) { }
}
