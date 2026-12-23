package com.example.contest.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.Map;

public interface LeaderboardDiagnosticsMapper {
    Map<String, Object> summary();

    Map<String, Object> checkpoint(@Param("contestId") long contestId);
}
