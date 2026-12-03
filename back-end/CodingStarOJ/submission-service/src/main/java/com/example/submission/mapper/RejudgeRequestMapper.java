package com.example.submission.mapper;

import com.example.pojo.entity.SubmissionRejudgeRequestEntity;
import com.example.pojo.entity.SubmissionRejudgeFenceEntity;
import org.apache.ibatis.annotations.Param;

public interface RejudgeRequestMapper {
    int insertPending(@Param("id") String id,@Param("hash") String hash);
    SubmissionRejudgeRequestEntity find(@Param("id") String id);
    SubmissionRejudgeRequestEntity lock(@Param("id") String id);
    int complete(@Param("id") String id,@Param("superseded") boolean superseded);
    long highWater(@Param("contestId") Long contestId,@Param("problemId") Long problemId);
    int initializeRange(@Param("id") String id,@Param("upper") long upper);
    int progress(@Param("id") String id,@Param("cursor") long cursor);
    int createFence(@Param("contestId") Long contestId,@Param("problemId") Long problemId);
    SubmissionRejudgeFenceEntity lockFence(@Param("contestId") Long contestId,@Param("problemId") Long problemId);
    int advanceFence(@Param("contestId") Long contestId,@Param("problemId") Long problemId,
                     @Param("sequence") long sequence,@Param("requestId") String requestId);
}
