package com.example.problem.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface AiGenerationLogMapper {

    record Checkpoint(String payload, String lastError) {}
    record Status(String status, String stage, int eventCount) {}

    int saveArtifact(@Param("id") String id, @Param("stage") String stage, @Param("payload") String payload);

    String approvedArtifact(@Param("id") String id, @Param("stage") String stage);

    int copyCheckpoint(@Param("parent") String parent, @Param("child") String child, @Param("payload") String payload);

    Checkpoint checkpoint(@Param("id") String id);

    int clearCheckpoint(@Param("id") String id);

    int saveStage(@Param("id") String id,
                  @Param("stage") String stage,
                  @Param("payload") String payload,
                  @Param("durationMs") long durationMs);

    List<String> stagePayloads(@Param("id") String id);

    Status ownedStatus(@Param("id") String id, @Param("owner") long owner);
}
