package com.example.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@TableName("oj_contest")
@Getter
@Setter
public class ContestEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String title;
    private String description;
    private String scoringMode;
    private String status;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private LocalDateTime registrationStartAt;
    private LocalDateTime registrationEndAt;
    /** Reserved for the deferred scoreboard freeze; never written by the first release. */
    private LocalDateTime freezeAt;
    /**
     * Contest-level release switch (oj_contest.problems_public, default false). It only takes
     * effect once the contest has ENDED or was CANCELLED; while the contest is DRAFT or
     * PUBLISHED it is persisted but never relaxes the hiding rules.
     */
    private Boolean problemsPublic;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}