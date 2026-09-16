package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class CreateAiTestGenerationDTO {
    private Integer caseCount;
    private String strategy;
    private List<String> categories;
    private Boolean avoidExistingCases;
    private Long seed;
    private String additionalRequirements;

}
