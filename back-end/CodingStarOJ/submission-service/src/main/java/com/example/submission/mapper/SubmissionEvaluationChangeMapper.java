package com.example.submission.mapper;

import com.example.pojo.submission.EvaluationChangeCommand;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** Durable version changes and their fixed membership, owned by submission-service. */
public interface SubmissionEvaluationChangeMapper {
    record Change(String id, long contestId, long problemId, long changeSequence, String commandJson,
                  String state, long cursorSubmissionId, long lastSubmissionId) { }
    record Progress(long total, long completed, long superseded) { }
    record Round(long id, long rejudgeRound) { }

    Change find(@Param("requestId") String requestId);
    Change latest(@Param("contestId") Long contestId, @Param("problemId") Long problemId);
    long highWater(@Param("contestId") Long contestId, @Param("problemId") Long problemId);
    int create(@Param("command") EvaluationChangeCommand command, @Param("json") String json, @Param("upper") long upper);
    List<Long> batch(@Param("change") Change change, @Param("limit") int limit);
    List<String> lockTaskIds(@Param("id") Long id);
    Round lockSubmission(@Param("id") Long id);
    int resetRound(@Param("id") Long id, @Param("nextRound") long nextRound, @Param("version") String version,
                   @Param("policy") String policy, @Param("score") int score);
    int retireTasks(@Param("id") Long id, @Param("round") long round);
    int clearCases(@Param("id") Long id);
    int addMember(@Param("requestId") String requestId, @Param("id") Long id, @Param("round") long round);
    int advance(@Param("requestId") String requestId, @Param("cursor") long cursor, @Param("state") String state);
    Progress progress(@Param("requestId") String requestId);
    int markActive(@Param("requestId") String requestId);
    List<String> due(@Param("limit") int limit);
    List<Long> lockPending(@Param("limit") int limit);
    List<Round> lockWaiting(@Param("requestId") String requestId, @Param("limit") int limit);
    int queue(@Param("id") Long id, @Param("round") long round);
}
