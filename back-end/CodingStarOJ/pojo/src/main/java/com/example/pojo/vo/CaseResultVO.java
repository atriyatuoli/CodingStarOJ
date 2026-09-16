package com.example.pojo.vo;

import lombok.Getter;
import lombok.Setter;

import com.example.pojo.enums.CaseStatus;

@Getter
@Setter
public class CaseResultVO {
    private Integer index;
    private CaseStatus status;
    /** Baseline-adjusted CPU time rounded up to milliseconds. */
    private Long timeMs;
    /** Baseline-adjusted CPU time in microseconds, used for sub-millisecond display. */
    private Long timeUs;
    /** Baseline-adjusted peak resident memory. */
    private Long memoryKb;
    /** Teacher-only raw CPU time. */
    private Long cpuTimeUs;
    /** Teacher-only raw wall-clock time. */
    private Long wallTimeUs;
    /** Teacher-only raw peak resident memory. */
    private Long rawMemoryKb;
    /** Teacher-only runtime memory baseline. */
    private Long memoryBaselineKb;
    private String metricsVersion;
    private String message;
    private String expectedOutput;
    private String actualOutput;
    /** True when this case comes from the problem's public sample data. */
    private boolean sample;
    /** True when expectedOutput/actualOutput were withheld from this viewer. */
    private boolean outputHidden;

}
