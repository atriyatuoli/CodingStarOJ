package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

/** Number of test cases backing a problem, used for IOI score ratios. */
@Getter
@Setter
public class ProblemCaseCountRow {
    private Long problemId;
    private Integer caseCount;
}