package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class AiProblemGenerationPreviewVO {
    private String title;
    private String statement;
    private String description;
    private String inputDescription;
    private String outputDescription;
    private String constraints;
    private List<AiProblemGenerationSampleVO> samples = new ArrayList<>();
    private String complexity;
    private String validationSummary;

}