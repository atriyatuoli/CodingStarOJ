package com.example.submission.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

public interface SubmissionDiagnosticsMapper {
    List<Map<String, Object>> states();
    Map<String, Object> handoff();
    List<Map<String, Object>> events();
    long expiredLeases();
    List<Map<String, Object>> rounds(@Param("taskId") String taskId, @Param("submissionId") Long submissionId);
    List<Map<String, Object>> taskEvents(@Param("taskId") String taskId);
}
