package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ContestProblemVO {
    private Long problemId;
    private String problemKey;
    private String title;
    private Integer orderIndex;
    private Integer score;
}
