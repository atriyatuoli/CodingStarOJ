package com.example.coach.mapper;

import com.example.pojo.entity.CoachSessionEntity;
import com.example.pojo.vo.CoachSessionVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface CoachSessionMapper {
    int lockAdmission();

    String findActiveId(@Param("userId") long userId, @Param("submissionId") long submissionId,
            @Param("now") long now);

    CoachSessionEntity findSession(@Param("id") String id, @Param("owner") Long owner, @Param("now") long now);

    CoachSessionEntity findLiveRun(@Param("taskId") String taskId, @Param("now") long now);

    String findReceipt(@Param("hash") String hash);

    void rememberCreate(@Param("hash") String hash, @Param("sessionId") String sessionId,
            @Param("expiresAt") long expiresAt);

    void create(@Param("id") String id, @Param("userId") long userId, @Param("submissionId") long submissionId,
            @Param("problemId") long problemId, @Param("version") String version,
            @Param("disclosure") String disclosure, @Param("now") long now, @Param("expiresAt") long expiresAt);

    void savePrediction(@Param("id") String id, @Param("candidateId") String candidateId,
            @Param("prediction") String prediction);

    void queue(@Param("id") String id);

    void markRunning(@Param("id") String id);

    int deliver(@Param("view") CoachSessionVO view, @Param("now") long now);

    void markFailed(@Param("id") String id, @Param("message") String message);

    void deleteOwned(@Param("userId") long userId, @Param("id") String id);

    void deleteExpiredForSubmission(@Param("userId") long userId, @Param("submissionId") long submissionId,
            @Param("now") long now);

    void deleteExpired(@Param("now") long now);

    void deleteExpiredReceipts(@Param("now") long now);
}
