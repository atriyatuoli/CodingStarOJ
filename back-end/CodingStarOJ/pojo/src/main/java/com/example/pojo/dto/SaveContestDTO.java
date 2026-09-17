package com.example.pojo.dto;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class SaveContestDTO {
    private String title;
    private String description;
    private String scoringMode;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private LocalDateTime registrationStartAt;
    private LocalDateTime registrationEndAt;
    /** 封榜参数占位；本期只读写，不产生封榜行为。 */
    private LocalDateTime freezeAt;
    /**
     * Contest-level release switch. Omitted or null means "keep the stored value"; false is the
     * default for a new contest. It is persisted at any status but only affects visibility once
     * the contest has ENDED or was CANCELLED.
     */
    private Boolean problemsPublic;
    private List<ContestProblemInputDTO> problems = new ArrayList<>();
}