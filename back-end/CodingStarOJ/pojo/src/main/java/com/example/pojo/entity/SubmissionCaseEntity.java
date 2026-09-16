package com.example.pojo.entity;

import lombok.Getter;
import lombok.Setter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("oj_submission_case")
@Getter
@Setter
public class SubmissionCaseEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long submissionId;
    private Integer caseIndex;
    private String status;
    /** Baseline-adjusted CPU time rounded up to milliseconds; retained for API compatibility. */
    private Long timeMs;
    /** Baseline-adjusted CPU time in microseconds. */
    private Long timeUs;
    /** Raw process-tree CPU time reported by the sandbox supervisor. */
    private Long cpuTimeUs;
    /** Raw monotonic wall-clock time reported by the sandbox supervisor. */
    private Long wallTimeUs;
    /** Baseline-adjusted peak resident memory; retained for API compatibility. */
    private Long memoryKb;
    /** Raw peak resident memory before language-runtime normalization. */
    private Long rawMemoryKb;
    /** Runtime baseline subtracted from rawMemoryKb for this execution. */
    private Long memoryBaselineKb;
    private String metricsVersion;
    private String message;
    private String expectedOutput;
    private String actualOutput;
    /** Mirrors oj_test_case.sample so results can be redacted without re-reading test data. */
    private Boolean sample;
    private LocalDateTime createdAt;

}
