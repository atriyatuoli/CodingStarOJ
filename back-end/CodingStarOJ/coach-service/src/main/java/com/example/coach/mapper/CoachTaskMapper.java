package com.example.coach.mapper;

import com.example.pojo.entity.CoachSessionTaskEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface CoachTaskMapper {
    String findDiagnosisId(@Param("sessionId") String sessionId);

    CoachSessionTaskEntity findRequest(@Param("sessionId") String sessionId, @Param("requestId") String requestId);

    String firstRunId(@Param("sessionId") String sessionId, @Param("candidateId") String candidateId);

    long userCountSince(@Param("userId") long userId, @Param("since") long since);

    long totalCountSince(@Param("since") long since);

    long sessionCount(@Param("sessionId") String sessionId);

    void enqueue(@Param("id") String id, @Param("sessionId") String sessionId, @Param("userId") long userId,
            @Param("submissionId") long submissionId, @Param("requestId") String requestId,
            @Param("action") String action, @Param("candidateId") String candidateId, @Param("now") long now);

    List<String> pendingIds();

    void confirmPublished(@Param("id") String id);

    void markReceived(@Param("id") String id);

    void cancelPending(@Param("userId") long userId, @Param("sessionId") String sessionId);

    long runningCount();

    CoachSessionTaskEntity nextReceived(@Param("now") long now);

    void markRunning(@Param("id") String id, @Param("deadline") long deadline);

    int finishBeforeDeadline(@Param("id") String id, @Param("now") long now);

    void cancelDelivery(@Param("id") String id);

    int failRunning(@Param("id") String id);

    List<CoachSessionTaskEntity> expiredRunning(@Param("now") long now);

    void deleteExpired(@Param("before") long before);

    long completedDistanceRuns(@Param("sessionId") String sessionId);

    List<String> distanceOutcomes(@Param("sessionId") String sessionId, @Param("rounds") int rounds);
}
