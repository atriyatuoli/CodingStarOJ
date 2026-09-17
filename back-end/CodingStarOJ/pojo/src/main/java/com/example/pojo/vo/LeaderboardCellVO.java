package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** One participant x one problem cell of the leaderboard. */
@Getter
@Setter
public class LeaderboardCellVO {
    private Long problemId;
    /** SOLVED / WRONG_ATTEMPTS / NOT_SUBMITTED / JUDGE_FAILED. */
    private String result;
    private boolean solved;
    private Integer score;
    /** Minutes from contest start to the first accepted submission. Null when unsolved. */
    private Integer solveTimeMinutes;
    /** Erroneous attempts counted before the first accepted submission (ICPC). */
    private int wrongAttempts;
    /** Time of the last submission that achieved this cell's score (IOI). */
    private LocalDateTime lastScoreAt;
    /** True while at least one submission of this cell is still judging. */
    private boolean pending;
}