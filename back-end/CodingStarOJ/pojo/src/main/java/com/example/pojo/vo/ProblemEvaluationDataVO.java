package com.example.pojo.vo;

import com.example.pojo.enums.Language;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable problem-owned judging data. Never expose this payload through a browser API. */
public record ProblemEvaluationDataVO(int schemaVersion, ProblemFactsVO problem,
                                      long timeLimitMs, long memoryLimitMb, String comparisonPolicy,
                                      List<ReferenceVersion> referenceSolutions, List<Case> cases,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) Map<Language, ExecutionLimits> languageLimits) {
    public static final String COMPARISON_POLICY = "lines-trailing-whitespace-v1";

    public ProblemEvaluationDataVO {
        referenceSolutions = List.copyOf(referenceSolutions);
        cases = List.copyOf(cases);
        if (languageLimits != null) {
            var limits = new EnumMap<Language, ExecutionLimits>(Language.class);
            limits.putAll(languageLimits);
            languageLimits = Collections.unmodifiableMap(limits);
        }
    }

    /** Original schema predates language-specific limits. Keep its serialized bytes stable. */
    public ProblemEvaluationDataVO(int schemaVersion, ProblemFactsVO problem, long timeLimitMs, long memoryLimitMb,
                                   String comparisonPolicy, List<ReferenceVersion> referenceSolutions, List<Case> cases) {
        this(schemaVersion, problem, timeLimitMs, memoryLimitMb, comparisonPolicy, referenceSolutions, cases, null);
    }

    public boolean supportsLimitPolicy() {
        if (schemaVersion == 1) return languageLimits == null;
        return (schemaVersion == 2 || schemaVersion == 3) && languageLimits != null && problem != null
                && languageLimits.keySet().containsAll(problem.supportedLanguages())
                && languageLimits.containsKey(Language.CPP17)
                && referenceSolutions.stream().allMatch(reference -> languageLimits.keySet().stream()
                        .anyMatch(language -> language.name().equals(reference.language())))
                && languageLimits.values().stream().allMatch(limits ->
                        limits != null && limits.timeLimitMs() > 0 && limits.memoryLimitMb() > 0);
    }

    public ExecutionLimits limitsFor(Language language) {
        if (schemaVersion == 1) return new ExecutionLimits(timeLimitMs, memoryLimitMb);
        return Objects.requireNonNull(languageLimits.get(language), "Missing captured language limits");
    }

    public record ReferenceVersion(Long solutionId, String language, Integer version) { }

    public record Case(int caseIndex, String inputData, String expectedOutput, boolean sample) { }
}
