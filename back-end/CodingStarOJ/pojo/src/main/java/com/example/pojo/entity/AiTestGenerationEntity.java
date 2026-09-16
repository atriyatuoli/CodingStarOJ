package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_ai_test_generation")
@Getter
@Setter
public class AiTestGenerationEntity {
    @TableId(type = IdType.INPUT)
    private String id;
    private Long problemId;
    private String problemKey;
    private Long userId;
    private String status;
    private Integer requestedCount;
    private Integer generatedCount;
    private Integer validCount;
    private String strategy;
    private String categories;
    private Boolean avoidExistingCases;
    private Long seedValue;
    private String additionalRequirements;
    private String idempotencyKey;
    private String requestHash;
    private String problemVersionHash;
    private String inputSpec;
    private String stage;
    private String warnings;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;

}
