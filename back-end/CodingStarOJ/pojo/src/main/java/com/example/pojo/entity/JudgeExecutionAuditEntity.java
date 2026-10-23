package com.example.pojo.entity;

import lombok.Data;
import java.time.LocalDateTime;

/** Submission-owned execution history; diagnostics and program data never enter this record. */
@Data
public class JudgeExecutionAuditEntity {
    private Long id;
    private String taskId;
    private Long evaluationRound;
    private Long attempt;
    private String eventType;
    private Long actorId;
    private String requestKey;
    private String reason;
    private LocalDateTime nextExecutionAt;
    private LocalDateTime createdAt;
}
