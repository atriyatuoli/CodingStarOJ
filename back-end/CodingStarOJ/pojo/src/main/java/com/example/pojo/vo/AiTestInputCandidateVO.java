package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.AiCandidateValidationStatus;

import java.time.LocalDateTime;
import java.util.List;

@Getter
@Setter
public class AiTestInputCandidateVO {
    private String candidateId;
    private String category;
    private String inputData;
    private String explanation;
    private List<String> coveredRisks;
    private AiCandidateValidationStatus validationStatus;
    private List<String> warnings;
    private String expectedOutput;
    private String validationDetail;
    private String solutionAgreement;
    private String oracleFingerprint;
    private Integer discriminationScore;
    private Boolean saved;
    private Boolean promoted;
    private Integer promotedCaseIndex;
    private Long reviewedBy;
    private LocalDateTime reviewedAt;

}
