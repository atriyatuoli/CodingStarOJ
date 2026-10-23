package com.example.pojo.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import com.example.pojo.enums.JudgeTaskState;

import java.time.LocalDateTime;

/** Submission-owned Outbox and durable consumer handoff, one row per evaluation round. */
@Data
@TableName("oj_judge_task")
public class JudgeTaskEntity {
    @TableId
    private String id;
    private Long submissionId;
    private Long evaluationRound;
    private JudgeTaskState state;
    private Integer dispatchAttempts;
    private LocalDateTime nextDispatchAt;
    private String dispatchOwner;
    private LocalDateTime dispatchLeaseUntil;
    private LocalDateTime publishedAt;
    private LocalDateTime receivedAt;
    private Integer executionAttempts;
    private Long fencingToken;
    private Boolean attemptStarted;
    private Integer cycleAttempts;
    private Integer maxAttempts;
    private String leaseOwner;
    private LocalDateTime leaseUntil;
    private LocalDateTime nextExecutionAt;
    private String lastExecutionError;
    private String lastDispatchError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
