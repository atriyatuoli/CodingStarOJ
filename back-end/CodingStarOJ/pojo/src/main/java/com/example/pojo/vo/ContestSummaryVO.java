package com.example.pojo.vo;

import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
public class ContestSummaryVO {
    private Long contestId;
    private String title;
    private ContestScoringMode scoringMode;
    private ContestStatus status;
    private ContestPhase phase;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private LocalDateTime registrationStartAt;
    private LocalDateTime registrationEndAt;
    private boolean registered;
    private boolean registrationOpen;
}