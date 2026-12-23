package com.example.submission.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.JudgeTaskEntity;
import com.example.pojo.entity.JudgeExecutionAuditEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.JudgeTaskState;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface JudgeTaskMapper extends BaseMapper<JudgeTaskEntity> {
    LocalDateTime databaseNow();
    List<JudgeExecutionAuditEntity> executionHistory(@Param("taskId") String taskId);
    JudgeExecutionAuditEntity retryRequest(@Param("taskId") String taskId, @Param("requestKey") String requestKey);
    List<JudgeTaskEntity> readyExecution(@Param("now") LocalDateTime now, @Param("limit") int limit);
    List<JudgeTaskEntity> expiredExecution(@Param("now") LocalDateTime now, @Param("limit") int limit);
    int executionAudit(@Param("task") JudgeTaskEntity task, @Param("event") String event,
                       @Param("actor") Long actor, @Param("requestKey") String requestKey,
                       @Param("reason") String reason, @Param("now") LocalDateTime now);
    int resultEvent(@Param("id") String id, @Param("task") JudgeTaskEntity task,
                    @Param("submission") SubmissionEntity submission, @Param("now") LocalDateTime now);
    int lockAdmission();
    List<Long> activeSubmissions(@Param("userId") Long userId, @Param("limit") int limit);
    int insertPending(@Param("id") String id, @Param("submissionId") Long submissionId, @Param("round") long round);
    List<JudgeTaskEntity> dueDispatch(@Param("limit") int limit);
    int claimDispatch(@Param("id") String id, @Param("owner") String owner, @Param("leaseMs") long leaseMs);
    int confirmDispatch(@Param("id") String id, @Param("owner") String owner);
    int retryDispatch(@Param("id") String id, @Param("owner") String owner,
                      @Param("delayMs") long delayMs, @Param("error") String error);

    JudgeTaskEntity lockTask(@Param("id") String id);
    JudgeTaskEntity lockRound(@Param("submissionId") long submissionId, @Param("round") long round);
    int markReceived(@Param("id") String id, @Param("state") JudgeTaskState state);
}
