package com.example.problem.mapper;

import com.example.pojo.submission.EvaluationChangeReceipt;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ProblemEvaluationChangeMapper {

    record Identity(long problemId, String fingerprint) {}
    record Summary(String id, long sequence, String kind, String state, LocalDateTime effectiveAt,
                   String error, LocalDateTime createdAt, LocalDateTime updatedAt) {}
    record Progress(long total, long completed, long superseded, long pending) {}
    record Operation(String id, Long problemId, long sequence, String state, String base, String target,
                     String plan, String owner, long fence, int attempts, boolean cacheDirty) {}

    Identity identity(@Param("id") String id);

    String reply(@Param("id") String id);

    int remember(@Param("id") String id, @Param("fingerprint") String fingerprint, @Param("reply") String reply);

    boolean inProgress(@Param("problemId") long problemId);

    int insertChange(@Param("id") String id,
                     @Param("problemId") long problemId,
                     @Param("kind") String kind,
                     @Param("fingerprint") String fingerprint,
                     @Param("base") String base,
                     @Param("target") String target,
                     @Param("plan") String plan,
                     @Param("now") LocalDateTime now);

    List<Long> affectedContests(@Param("problemId") long problemId, @Param("now") LocalDateTime now);

    int addScope(@Param("id") String id, @Param("contestId") long contestId);

    long sequence(@Param("id") String id);

    int applyImmediately(@Param("id") String id, @Param("now") LocalDateTime now);

    Summary summary(@Param("problemId") long problemId, @Param("id") String id);

    Progress progress(@Param("id") String id);

    String latest(@Param("problemId") long problemId);

    int promote(@Param("problemId") long problemId,
                @Param("candidateId") String candidateId,
                @Param("caseIndex") int caseIndex,
                @Param("now") LocalDateTime now);

    int advanceSequence(@Param("problemId") long problemId,
                        @Param("sequence") long sequence,
                        @Param("now") LocalDateTime now);

    List<String> due(@Param("now") LocalDateTime now);

    int resume(@Param("id") String id, @Param("now") LocalDateTime now);

    int claim(@Param("id") String id,
              @Param("owner") String owner,
              @Param("now") LocalDateTime now,
              @Param("until") LocalDateTime until);

    Operation operation(@Param("id") String id);

    int defer(@Param("op") Operation op,
              @Param("nextAttempt") LocalDateTime nextAttempt,
              @Param("now") LocalDateTime now);

    Long waitingContest(@Param("id") String id);

    int saveCommand(@Param("id") String id, @Param("contestId") long contestId, @Param("command") String command);

    int markEffective(@Param("id") String id, @Param("now") LocalDateTime now);

    int markCacheClean(@Param("id") String id);

    String nextToPrepare(@Param("id") String id);

    String nextToCommit(@Param("id") String id);

    String nextToObserve(@Param("id") String id);

    int saveReceipt(@Param("id") String id,
                    @Param("contestId") long contestId,
                    @Param("receipt") EvaluationChangeReceipt receipt,
                    @Param("prepared") boolean prepared,
                    @Param("committed") boolean committed,
                    @Param("now") LocalDateTime now);

    String lockLease(@Param("op") Operation op, @Param("now") LocalDateTime now);

    int transition(@Param("op") Operation op,
                   @Param("next") String next,
                   @Param("nextAttempt") LocalDateTime nextAttempt,
                   @Param("now") LocalDateTime now);
}
