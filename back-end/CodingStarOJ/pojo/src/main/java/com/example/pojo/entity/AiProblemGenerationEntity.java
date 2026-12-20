package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_ai_problem_generation")
@Getter
@Setter
public class AiProblemGenerationEntity {
    @TableId(type = IdType.INPUT)
    private String id;
    private Long userId;
    private String status;
    private String stage;
    private String topicHint;
    private String tagCodes;
    private String difficulty;
    private String targetLanguages;
    private Integer requestedTestCount;
    private String additionalRequirements;
    private Long seedValue;
    private String idempotencyKey;
    private String requestHash;
    private String packageJson;
    private String validationReport;
    /** SHA-256 fingerprint of the immutable candidate package awaiting review. */
    private String candidateVersion;
    private String problemKey;
    private Long problemId;
    private String publicationIdempotencyKey;
    private Long publishedBy;
    private LocalDateTime publishedAt;
    private String errorMessage;
    /** Current worker lease owner. A unique attempt owner is used for fencing. */
    private String leaseOwner;
    /** Database timestamp at which the current worker lease expires. */
    private LocalDateTime leaseUntil;
    /** Monotonically increasing fencing token assigned on every successful claim. */
    private Long fencingToken;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;

}
