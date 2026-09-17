package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

/** A contest participant that produced at least one submission, with the display name. */
@Getter
@Setter
public class LeaderboardUserRow {
    private Long userId;
    private String nickname;
}