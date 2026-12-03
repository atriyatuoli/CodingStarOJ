package com.example.pojo.vo;

/** Problem-owned confirmation barrier around a contest's submission snapshot. */
public record ProblemEvaluationBarrierVO(long sequence, long pending) { }
