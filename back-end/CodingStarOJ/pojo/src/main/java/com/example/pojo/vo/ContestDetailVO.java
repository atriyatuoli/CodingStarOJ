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
public class ContestDetailVO {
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
    private boolean registered;
    private boolean registrationOpen;
    /**
     * True while the viewer must not see the problem set yet. Set for non-teachers before
     * the contest starts; the problem list is then returned empty and the UI shows a
     * "problems are published at start" placeholder with no problem count.
     */
    private boolean problemsHidden;
    private List<ContestProblemVO> problems = new ArrayList<>();
}