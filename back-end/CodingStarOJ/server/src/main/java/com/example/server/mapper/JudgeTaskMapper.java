package com.example.server.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.JudgeTaskEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface JudgeTaskMapper extends BaseMapper<JudgeTaskEntity> {
    int lockAdmission();
    List<Long> activeSubmissions(@Param("userId") Long userId, @Param("limit") int limit);
    int insertPending(@Param("id") String id, @Param("submissionId") Long submissionId, @Param("round") long round);
    List<JudgeTaskEntity> dueDispatch(@Param("limit") int limit);
    int claimDispatch(@Param("id") String id, @Param("owner") String owner, @Param("leaseMs") long leaseMs);
    int confirmDispatch(@Param("id") String id, @Param("owner") String owner);
    int retryDispatch(@Param("id") String id, @Param("owner") String owner,
                      @Param("delayMs") long delayMs, @Param("error") String error);
}
