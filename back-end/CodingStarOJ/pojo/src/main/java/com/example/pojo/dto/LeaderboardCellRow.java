package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * One submission of a contest, flattened for the leaderboard read model. Every scoring
 * rule is applied in Java so ICPC penalty and IOI best-score behaviour stay unit-testable
 * without a live database.
 */
@Getter
@Setter
public class LeaderboardCellRow {
    private Long submissionId;
    private Long userId;
    private Long problemId;
    private String status;
    private String verdict;
    /** Persisted IOI score. Null for ICPC contests and for submissions still judging. */
    private Long score;
    private LocalDateTime createdAt;
}