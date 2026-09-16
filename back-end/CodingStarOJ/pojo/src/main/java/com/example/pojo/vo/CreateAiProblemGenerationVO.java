package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.AiProblemGenerationStatus;

import java.time.LocalDateTime;

@Getter
@Setter
public class CreateAiProblemGenerationVO {
    private String generationId;
    private AiProblemGenerationStatus status;
    private Integer requestedTestCount;
    private LocalDateTime createdAt;

    public CreateAiProblemGenerationVO() { }
    public CreateAiProblemGenerationVO(String generationId, AiProblemGenerationStatus status, Integer requestedTestCount, LocalDateTime createdAt) {
        this.generationId = generationId;
        this.status = status;
        this.requestedTestCount = requestedTestCount;
        this.createdAt = createdAt;
    }
}
