package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_ai_test_input_candidate")
@Getter
@Setter
public class AiTestInputCandidateEntity {
    @TableId(type = IdType.INPUT)
    private String id;
    private String generationId;
    private Integer candidateIndex;
    private String category;
    private String inputData;
    private String explanation;
    private String coveredRisks;
    private String validationStatus;
    private String warnings;
    private String expectedOutput;
    private String validationDetail;
    private String solutionAgreement;
    private String oracleFingerprint;
    private Integer discriminationScore;
    private Boolean saved;
    private Boolean promoted;
    private Integer promotedCaseIndex;
    private Long reviewedBy;
    private LocalDateTime createdAt;
    private LocalDateTime savedAt;
    private LocalDateTime reviewedAt;
    private LocalDateTime promotedAt;

}
