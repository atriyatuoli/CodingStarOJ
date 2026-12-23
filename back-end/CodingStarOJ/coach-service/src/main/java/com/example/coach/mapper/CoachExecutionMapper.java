package com.example.coach.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface CoachExecutionMapper {
    void begin(@Param("taskId") String taskId, @Param("now") long now);

    long countByAnswer(@Param("hash") String hash);

    void complete(@Param("taskId") String taskId, @Param("now") long now, @Param("basis") String basis,
            @Param("actualMicro") Long actualMicro, @Param("model") String model,
            @Param("inputTokens") Long inputTokens, @Param("outputTokens") Long outputTokens,
            @Param("effective") boolean effective, @Param("hash") String hash);

    void recordMetrics(@Param("taskId") String taskId, @Param("runOutcome") String runOutcome,
            @Param("accessMs") long accessMs, @Param("executionMs") long executionMs,
            @Param("deliveryMs") long deliveryMs);

    void closePending(@Param("taskId") String taskId, @Param("now") long now, @Param("reason") String reason);
}
