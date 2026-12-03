package com.example.pojo.vo;

/** Presence flags only; callers never need hidden tests or reference source to publish a contest. */
public record ProblemReadinessVO(ProblemFactsVO facts, boolean hiddenCasesReady) {
    public boolean usable() {
        return facts != null && !facts.archived() && "PUBLISHED".equals(facts.publicationStatus())
                && facts.referenceSolutionReady();
    }
}
