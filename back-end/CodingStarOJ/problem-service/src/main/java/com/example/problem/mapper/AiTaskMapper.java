package com.example.problem.mapper;

import com.example.problem.ai.task.AiTaskClaim;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface AiTaskMapper {

    record Retry(String state, String kind, String lastError, String retryId, String retryKey, int manualRetries, String rootId) {}
    record Delivery(String id, String kind, int attempts) {}
    record Identity(String kind, String state) {}
    record Execution(String root, String parent, String retry, int manualRetries, int dispatchAttempts, int attempts,
                     int specCalls, int generationCalls, int repairCalls, LocalDateTime deadline,
                     String reason, String lastRequest, long remainingMs, long elapsedMs) {}
    record Calls(boolean started, boolean inFlight, int spec, int generation, int repair) {}
    record Expiration(String kind, int attempts, boolean started, boolean inFlight) {}

    String lockAdmission();

    int accept(@Param("id") String id, @Param("kind") String kind, @Param("budgetUs") long budgetUs);

    String retryCause(@Param("id") String id);

    int resumeDraft(@Param("id") String id, @Param("budgetUs") long budgetUs);

    long countPending();

    long generationUser(@Param("id") String id, @Param("kind") String kind);

    long countPendingByUser(@Param("userId") long userId);

    Retry lockRetry(@Param("id") String id);

    String retryReason(@Param("id") String id);

    int linkParent(@Param("id") String id,
                   @Param("parent") String parent,
                   @Param("root") String root,
                   @Param("retries") int retries,
                   @Param("reason") String reason);

    int linkChild(@Param("id") String id, @Param("child") String child, @Param("key") String key);

    Execution execution(@Param("id") String id);

    List<Delivery> dueDispatch(@Param("limit") int limit);

    int claimDispatch(@Param("id") String id, @Param("owner") String owner, @Param("leaseUs") long leaseUs);

    int dispatched(@Param("id") String id,
                   @Param("owner") String owner,
                   @Param("state") String state,
                   @Param("error") String error,
                   @Param("retryUs") long retryUs);

    Identity lockIdentity(@Param("id") String id);

    int receive(@Param("id") String id);

    List<String> ready(@Param("limit") int limit);

    int countClaimed();

    int claim(@Param("id") String id,
              @Param("owner") String owner,
              @Param("leaseUs") long leaseUs,
              @Param("maxAttempts") int maxAttempts);

    AiTaskClaim currentClaim(@Param("id") String id);

    int renew(@Param("claim") AiTaskClaim claim, @Param("leaseUs") long leaseUs);

    int countClaims(@Param("claim") AiTaskClaim claim);

    String lockClaim(@Param("claim") AiTaskClaim claim);

    int finish(@Param("id") String id);

    String lastRequest(@Param("id") String id);

    Calls calls(@Param("id") String id);

    int beginCall(@Param("id") String id, @Param("stage") String stage, @Param("requestId") String requestId);

    int finishCall(@Param("id") String id);

    int cancelCall(@Param("id") String id, @Param("stage") String stage, @Param("previous") boolean previous);

    int waitForCapacity(@Param("id") String id, @Param("delayUs") long delayUs);

    List<String> expiredDeadlines(@Param("limit") int limit);

    Expiration lockDeadline(@Param("id") String id);

    List<String> expiredLeases(@Param("limit") int limit);

    Expiration lockExpiredLease(@Param("id") String id);

    int restoreReady(@Param("id") String id);

    Long remainingMs(@Param("id") String id);

    int terminate(@Param("id") String id, @Param("state") String state, @Param("code") String code);

    int progress(@Param("id") String id,
                 @Param("kind") String kind,
                 @Param("status") String status,
                 @Param("stage") String stage,
                 @Param("error") String error,
                 @Param("terminal") boolean terminal);
}
