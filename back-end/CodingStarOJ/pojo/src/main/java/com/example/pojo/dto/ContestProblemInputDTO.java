package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ContestProblemInputDTO {
    private String problemKey;
    /** Ignored for ICPC contests, which are ranked by solved count and penalty only. */
    private Integer score;
}