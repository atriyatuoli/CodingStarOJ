package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemStatementFormat;

import java.util.List;

@Getter
@Setter
public class SaveProblemDTO {
    private String problemKey;
    private ProblemStatementFormat statementFormat;
    private String statementContent;
    private String title;
    private String description;
    private String inputDescription;
    private String outputDescription;
    private String sampleInput;
    private String sampleOutput;
    private String constraints;
    private Long timeLimitMs;
    private Long memoryLimitMb;
    private List<Language> supportedLanguages;

}

