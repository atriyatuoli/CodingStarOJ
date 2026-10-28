package com.example.contest.service.impl;

import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.problem.service.ProblemService;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.*;
import java.time.LocalDateTime;
import java.util.List;

/** Adapts the old literal problem/case test data to the controlled legacy snapshot boundary. */
public class LegacyProblemEvaluationFixture implements ProblemEvaluationDirectory {
    private final ProblemService problems;
    public LegacyProblemEvaluationFixture(ProblemService problems) { this.problems=problems; }
    @Override public ProblemEvaluationVO capture(String key) {
        var problem=problems.getProblemEntityIncludingArchived(key);
        var facts=new ProblemFactsVO(problem.getId(),key,Boolean.TRUE.equals(problem.getArchived()),
                "PUBLISHED",List.of(Language.CPP17,Language.JAVA21),true);
        var cases=problems.listTestCases(problem.getId()).stream().map(item -> new ProblemEvaluationDataVO.Case(
                item.getCaseIndex(),item.getInputData(),item.getExpectedOutput(),Boolean.TRUE.equals(item.getSample()))).toList();
        return new ProblemEvaluationVO("a".repeat(64),LocalDateTime.of(2026,10,24,12,0),
                new ProblemEvaluationDataVO(1,facts,problem.getTimeLimitMs(),problem.getMemoryLimitMb(),
                        ProblemEvaluationDataVO.COMPARISON_POLICY,List.of(),cases));
    }
    @Override public ProblemFactsVO getFacts(String key) { return capture(key).data().problem(); }
    @Override public ProblemFactsVO getFactsById(Long id) { throw new UnsupportedOperationException(); }
    @Override public ProblemEvaluationVO getEvaluation(String version) { throw new UnsupportedOperationException(); }
}
