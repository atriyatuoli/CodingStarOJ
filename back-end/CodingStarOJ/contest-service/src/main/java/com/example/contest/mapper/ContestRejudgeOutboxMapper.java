package com.example.contest.mapper;

import com.example.pojo.entity.ContestRejudgeOutboxEntity;
import org.apache.ibatis.annotations.Param;
import java.util.List;

public interface ContestRejudgeOutboxMapper {
    int insert(@Param("id") String id,@Param("contestId") Long contestId,@Param("problemId") Long problemId,@Param("payload") String payload);
    long sequence(@Param("id") String id);
    int payload(@Param("id") String id,@Param("payload") String payload);
    List<ContestRejudgeOutboxEntity> due(@Param("limit") int limit);
    int claim(@Param("id") String id,@Param("owner") String owner);
    int complete(@Param("id") String id,@Param("owner") String owner);
    int failed(@Param("id") String id,@Param("owner") String owner,@Param("delayMs") long delayMs);
    List<com.example.contest.coordination.RejudgeHandoffState> states(@Param("contestId") Long contestId,@Param("problemIds") List<Long> problemIds);
}
