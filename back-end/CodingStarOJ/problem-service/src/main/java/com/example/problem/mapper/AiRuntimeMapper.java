package com.example.problem.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

public interface AiRuntimeMapper {

    List<Map<String, Object>> states();

    Map<String, Object> handoff();

    Map<String, Object> recovery();

    List<Map<String, Object>> stageTimings();

    Map<String, Object> execution(@Param("id") String id);

    List<Map<String, Object>> stages(@Param("id") String id);
}
