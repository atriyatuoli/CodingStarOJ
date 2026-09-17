package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class LeaderboardProblemVO {
    private Long problemId;
    private String problemKey;
    private String title;
    private Integer orderIndex;
    private Integer score;
}