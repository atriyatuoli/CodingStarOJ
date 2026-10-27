package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.Language;

import java.time.LocalDateTime;

@Getter
@Setter
public class ProblemSolutionVO implements EvaluationChangeResult {
    private ProblemEvaluationChangeVO operation;
    private Long id;
    private Language language;
    private String sourceCode;
    private Integer version;
    private Boolean active;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

}
