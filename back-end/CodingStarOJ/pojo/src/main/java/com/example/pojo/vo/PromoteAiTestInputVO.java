package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class PromoteAiTestInputVO implements EvaluationChangeResult {
    private ProblemEvaluationChangeVO operation;
    private Integer promotedCount;
    private List<Integer> caseIndexes;

    public PromoteAiTestInputVO() {
    }

    public PromoteAiTestInputVO(Integer promotedCount, List<Integer> caseIndexes) {
        this.promotedCount = promotedCount;
        this.caseIndexes = caseIndexes;
    }

}
