package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
public class ProblemTestCaseAdminVO implements EvaluationChangeResult {
    private Integer caseIndex;
    private boolean fileBacked;
    private int inputBytes;
    private int outputBytes;

    public void describeFiles(int inputSize, int outputSize) {
        fileBacked = true;
        inputBytes = inputSize;
        outputBytes = outputSize;
        inputData = "";
        expectedOutput = "";
    }
    private String inputData;
    private String expectedOutput;
    private boolean sample;
    private LocalDateTime createdAt;
    private ProblemEvaluationChangeVO operation;

}
