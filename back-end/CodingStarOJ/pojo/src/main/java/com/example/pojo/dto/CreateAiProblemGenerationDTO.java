package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class CreateAiProblemGenerationDTO {
    private String topicHint;
    private List<String> tagCodes;
    private String difficulty;
    private List<String> targetLanguages;
    private Integer testCaseCount;
    private String additionalRequirements;
    private Long seed;

}
