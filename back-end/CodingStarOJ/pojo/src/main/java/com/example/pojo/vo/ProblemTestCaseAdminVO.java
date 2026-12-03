package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
public class ProblemTestCaseAdminVO implements EvaluationChangeResult {
    private Integer caseIndex;
    private String inputData;
    private String expectedOutput;
    private boolean sample;
    private LocalDateTime createdAt;
    private ProblemEvaluationChangeVO operation;

}
