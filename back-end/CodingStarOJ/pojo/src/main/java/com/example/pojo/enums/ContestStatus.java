package com.example.pojo.enums;

import java.util.Locale;

/**
 * Persisted lifecycle state of a contest.
 *
 * <p>"Running" and "ended" are deliberately not persisted: they are derived from
 * {@code start_at} and {@code end_at} so a contest can never be stuck in a state that
 * contradicts the clock. Only states that a teacher actually decides are stored.</p>
 */
public enum ContestStatus {
    DRAFT,
    PUBLISHED,
    /** Terminal. Registrations stay, submissions stay, the leaderboard is withdrawn. */
    CANCELLED;

    public static ContestStatus from(String value) {
        if (value == null || value.isBlank()) return DRAFT;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return DRAFT;
        }
    }
}