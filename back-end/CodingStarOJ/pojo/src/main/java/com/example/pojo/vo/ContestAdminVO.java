package com.example.pojo.vo;

import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class ContestAdminVO {
    private Long contestId;
    private String title;
    private String description;
    private ContestScoringMode scoringMode;
    private ContestStatus status;
    private ContestPhase phase;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private LocalDateTime registrationStartAt;
    private LocalDateTime registrationEndAt;
    private LocalDateTime freezeAt;
    /** Contest-level release switch; only meaningful after ENDED/CANCELLED. */
    private Boolean problemsPublic;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private int registrationCount;
    private List<ContestProblemVO> problems = new ArrayList<>();
}