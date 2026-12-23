package com.example.contest.mapper;

import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ContestOperationMapper {
    record Operation(String id, Long contestId, long version, String kind, String state, String base,
                     String target, String owner, long fence, int attempts, String error) { }

    record Receipt(String id, Long contestId, String requestHash, long version, String kind, String state,
                   LocalDateTime effectiveAt, String error, LocalDateTime createdAt, LocalDateTime updatedAt) { }

    int insert(@Param("id") String id, @Param("contestId") Long contestId, @Param("kind") String kind,
               @Param("requestHash") String requestHash, @Param("base") String base, @Param("target") String target,
               @Param("state") String state, @Param("now") LocalDateTime now);

    int insertProblem(@Param("id") String id, @Param("problemId") Long problemId);

    List<Long> problemIds(@Param("id") String id);

    Receipt receipt(@Param("id") String id);

    Receipt latest(@Param("contestId") Long contestId);

    Operation operation(@Param("id") String id);

    int resume(@Param("id") String id, @Param("now") LocalDateTime now);

    List<String> due(@Param("now") LocalDateTime now);

    int claim(@Param("id") String id, @Param("owner") String owner, @Param("now") LocalDateTime now,
              @Param("until") LocalDateTime until);

    String lockOwned(@Param("op") Operation operation, @Param("now") LocalDateTime now);

    int defer(@Param("op") Operation operation, @Param("now") LocalDateTime now,
              @Param("next") LocalDateTime next);

    int confirm(@Param("op") Operation operation, @Param("now") LocalDateTime now);

    int updateTarget(@Param("id") String id, @Param("target") String target);

    int transition(@Param("op") Operation operation, @Param("state") String state,
                   @Param("error") String error, @Param("now") LocalDateTime now);
}
