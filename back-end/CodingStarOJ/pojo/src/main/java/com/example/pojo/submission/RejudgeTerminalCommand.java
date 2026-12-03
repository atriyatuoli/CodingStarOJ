package com.example.pojo.submission;

import com.example.pojo.enums.ContestScoringMode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

/** Trusted, fixed basis for the existing terminal-only rejudge handoff. */
public record RejudgeTerminalCommand(@NotNull @Pattern(regexp="[a-f0-9-]{36}") String requestId,
                                     @NotNull @Positive Long contestId, @NotNull @Positive Long problemId,
                                     @NotNull @Pattern(regexp="[a-f0-9]{64}") String evaluationVersion,
                                     @NotNull ContestScoringMode scoringMode, @Min(1) @Max(100000) int problemScore,
                                     @Positive long changeSequence) { }
