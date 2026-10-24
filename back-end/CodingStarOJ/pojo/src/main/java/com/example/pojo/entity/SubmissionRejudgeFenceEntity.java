package com.example.pojo.entity;

import lombok.Data;

@Data
public class SubmissionRejudgeFenceEntity {
    private Long contestId;
    private Long problemId;
    private long changeSequence;
    private String requestId;
}
