package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/** One ranked participant row. Never carries the username or the user id. */
@Getter
@Setter
public class LeaderboardEntryVO {
    /** Opaque, contest-scoped row identifier; stable across requests for one participant. */
    private String rowToken;
    private int rank;
    private String nickname;
    private int solvedCount;
    private int totalScore;
    private long penaltySeconds;
    private List<LeaderboardCellVO> cells = new ArrayList<>();
}