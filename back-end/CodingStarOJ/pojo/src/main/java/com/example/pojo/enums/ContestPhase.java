package com.example.pojo.enums;

/**
 * Derived, non-persisted phase of a published contest. Computed from the contest window
 * and the current clock so the reported phase always matches the timestamps.
 */
public enum ContestPhase {
    UPCOMING,
    RUNNING,
    ENDED,
    CANCELLED
}