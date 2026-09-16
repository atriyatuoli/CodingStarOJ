package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.AiProblemGenerationStatus;

@Getter
@Setter
public class AiProblemGenerationPublicationVO {
    private String generationId;
    private AiProblemGenerationStatus status;
    private String problemKey;
    private Long problemId;
    private String version;

}