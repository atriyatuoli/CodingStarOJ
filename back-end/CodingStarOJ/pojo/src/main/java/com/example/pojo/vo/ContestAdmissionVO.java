package com.example.pojo.vo;

import com.example.pojo.enums.ContestScoringMode;

import java.time.LocalDateTime;

public record ContestAdmissionVO(Long contestId, Long problemId, Long userId, LocalDateTime receivedAt,
                                 ContestScoringMode scoringMode, int problemScore, boolean testSubmission) {
}
