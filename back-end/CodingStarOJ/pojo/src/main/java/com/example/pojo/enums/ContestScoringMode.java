package com.example.pojo.enums;

import java.util.Locale;

/**
 * Scoring and ranking rule of a contest. A contest uses exactly one mode; mixing ICPC
 * penalty ranking with IOI partial scores has no accepted interpretation.
 */
public enum ContestScoringMode {
    /** Solved-count first, then penalty time. Failed attempts add a fixed penalty. */
    ICPC,
    /** Sum of the best score per problem. Every submission runs all test cases. */
    IOI;

    public static ContestScoringMode from(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}