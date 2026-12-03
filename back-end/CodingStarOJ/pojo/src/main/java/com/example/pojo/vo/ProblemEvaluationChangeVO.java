package com.example.pojo.vo;

import java.time.LocalDateTime;

public record ProblemEvaluationChangeVO(String operationId, long sequence, String kind, String state,
        boolean effective, boolean rejudgeComplete, boolean progressAvailable, long total, long completed,
        long superseded, long pending, String error, LocalDateTime createdAt, LocalDateTime updatedAt) { }
