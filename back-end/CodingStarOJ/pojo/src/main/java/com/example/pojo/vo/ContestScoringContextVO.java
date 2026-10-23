package com.example.pojo.vo;

import com.example.pojo.enums.ContestScoringMode;

public record ContestScoringContextVO(Long contestId, Long problemId,
                                      ContestScoringMode scoringMode, int problemScore) {
}
