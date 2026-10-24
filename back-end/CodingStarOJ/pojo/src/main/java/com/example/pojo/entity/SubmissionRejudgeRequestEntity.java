package com.example.pojo.entity;

import lombok.Data;
import java.time.LocalDateTime;

@Data
public class SubmissionRejudgeRequestEntity {
    private String id;
    private String requestHash;
    private long cursorSubmissionId;
    private Long lastSubmissionId;
    private boolean superseded;
    private LocalDateTime completedAt;
    private LocalDateTime createdAt;
}
