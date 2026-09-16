package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.AiGenerationStatus;

import java.time.LocalDateTime;
import java.util.List;

@Getter
@Setter
public class AiTestGenerationVO {
    private String generationId;
    private String problemId;
    private AiGenerationStatus status;
    private Integer requestedCount;
    private Integer generatedCount;
    private Integer validCount;
    private String stage;
    private String inputSpec;
    private List<AiTestInputCandidateVO> candidates;
    private List<String> warnings;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime finishedAt;

}
