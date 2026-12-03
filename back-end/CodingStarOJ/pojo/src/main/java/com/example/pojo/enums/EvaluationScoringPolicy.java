package com.example.pojo.enums;

public enum EvaluationScoringPolicy {
    LIBRARY_FAIL_FAST_V1,
    CONTEST_ICPC_V1,
    CONTEST_IOI_HIDDEN_V1;

    public static EvaluationScoringPolicy forContest(ContestScoringMode mode) {
        return switch (java.util.Objects.requireNonNull(mode, "Contest scoring mode is required")) {
            case ICPC -> CONTEST_ICPC_V1;
            case IOI -> CONTEST_IOI_HIDDEN_V1;
        };
    }

    public ContestScoringMode contestMode() {
        return switch (this) {
            case CONTEST_ICPC_V1 -> ContestScoringMode.ICPC;
            case CONTEST_IOI_HIDDEN_V1 -> ContestScoringMode.IOI;
            default -> throw new IllegalStateException("Submission scoring binding is invalid");
        };
    }
}
