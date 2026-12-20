package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.AiProblemGenerationStatus;

import java.time.LocalDateTime;

@Getter
@Setter
public class AiProblemGenerationVO {
    private String generationId;
    private AiTaskExecutionVO execution;
    private java.util.List<AiProblemStageVO> stages;
    private Integer resumeCandidateCount;
    private boolean retryable;
    private boolean retryFromTests;
    private java.util.List<String> targetLanguages;
    private java.util.List<String> referenceLanguages;
    private AiProblemGenerationStatus status;
    private String stage;
    private String topicHint;
    private String difficulty;
    private Integer requestedTestCount;
    private String problemKey;
    private String version;
    private AiProblemGenerationPreviewVO preview;
    private Long problemId;
    private String validationReport;
    private String validationSummary;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;

}
