package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class AiProblemGenerationPreviewVO {
    private String title;
    private boolean approvedDraft;
    private Integer timeLimitMs;
    private Integer memoryLimitMb;
    private List<CasePurpose> casePurposes;
    public record CasePurpose(int caseIndex, String category, String rationale) {}
    private String statement;
    private String description;
    private String inputDescription;
    private String outputDescription;
    private String constraints;
    private List<AiProblemGenerationSampleVO> samples = new ArrayList<>();
    private String complexity;
    private String validationSummary;
    private String algorithm;
    private String proof;
    private List<Reference> references;
    public record Reference(String language, String sourceCode) {}

}
