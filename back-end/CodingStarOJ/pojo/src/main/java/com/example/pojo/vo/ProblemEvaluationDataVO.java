package com.example.pojo.vo;

import java.util.List;

/** Immutable problem-owned judging data. Never expose this payload through a browser API. */
public record ProblemEvaluationDataVO(int schemaVersion, ProblemFactsVO problem,
                                      long timeLimitMs, long memoryLimitMb, String comparisonPolicy,
                                      List<ReferenceVersion> referenceSolutions, List<Case> cases) {
    public static final String COMPARISON_POLICY = "lines-trailing-whitespace-v1";

    public ProblemEvaluationDataVO {
        referenceSolutions = List.copyOf(referenceSolutions);
        cases = List.copyOf(cases);
    }

    public record ReferenceVersion(Long solutionId, String language, Integer version) { }

    public record Case(int caseIndex, String inputData, String expectedOutput, boolean sample) { }
}
