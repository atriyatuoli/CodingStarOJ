package com.example.pojo.enums;

public enum ProblemDifficulty {
    UNSET,
    EASY,
    MEDIUM,
    HARD;

    public static ProblemDifficulty from(String value) {
        if (value == null || value.isBlank()) return UNSET;
        try {
            return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
