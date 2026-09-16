package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.AiGenerationStatus;

import java.time.LocalDateTime;

@Getter
@Setter
public class CreateAiTestGenerationVO {
    private String generationId;
    private String problemId;
    private AiGenerationStatus status;
    private Integer requestedCount;
    private LocalDateTime createdAt;

}
