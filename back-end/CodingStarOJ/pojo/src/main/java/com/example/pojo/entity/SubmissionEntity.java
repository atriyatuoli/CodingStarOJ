package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_submission")
@Getter
@Setter
public class SubmissionEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long problemId;
    private String problemKey;
    private String language;
    private String sourceCode;
    private String idempotencyKey;
    private String status;
    private String verdict;
    private String compileOutput;
    private String runtimeMessage;
    /**
     * Null when the submission came from the public problem library. Contest attribution
     * is decided at submit time and is never re-derived from the contest window.
     */
    private Long contestId;
    /** IOI partial score, persisted when judging finishes. Null for ICPC submissions and pending rows. */
    private Long score;
    private LocalDateTime scoreComputedAt;
    /**
     * Rejudge fence. Bumped in the same conditional UPDATE that resets a terminal submission
     * back to QUEUED; judge writes must match the round they were queued with.
     */
    private Long rejudgeRound;
    /** Null marks legacy/unversioned judging; never infer an old version from today's tests. */
    private String evaluationVersion;
    @com.baomidou.mybatisplus.annotation.TableField(exist=false)
    private long evaluationCaptureSequence;
    /** Submission-owned scoring context, fixed together with the version before dispatch. */
    private String evaluationScoringPolicy;
    /** Contest problem points fixed at admission; null for library/legacy submissions. */
    private Integer evaluationProblemScore;
    /**
     * Frozen at submit time: true when a teacher submitted through the trial-run exemption.
     * Never recomputed from the current role, so history stays stable.
     */
    private Boolean testSubmission;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;

}
