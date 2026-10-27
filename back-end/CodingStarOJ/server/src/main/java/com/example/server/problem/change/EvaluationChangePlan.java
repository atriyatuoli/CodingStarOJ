package com.example.server.problem.change;

import com.example.pojo.entity.TestCaseEntity;
import java.util.List;

/** Stored only in the problem owner; never returned through a progress response. */
public record EvaluationChangePlan(List<TestCaseEntity> cases, List<Long> activeSolutions, List<Promotion> promotions) {
    public EvaluationChangePlan {
        cases=List.copyOf(cases); activeSolutions=List.copyOf(activeSolutions); promotions=List.copyOf(promotions);
    }
    public record Promotion(String candidateId, int caseIndex) { }
}
