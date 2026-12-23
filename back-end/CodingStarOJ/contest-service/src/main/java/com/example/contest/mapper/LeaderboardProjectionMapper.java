package com.example.contest.mapper;

import com.example.pojo.submission.LeaderboardEvents.Event;
import com.example.pojo.submission.LeaderboardEvents.Progress;
import com.example.pojo.submission.LeaderboardEvents.Query;
import com.example.pojo.submission.SubmissionFacts;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface LeaderboardProjectionMapper {
    record Checkpoint(String epoch, long applied, long generation, boolean rebuilding, LocalDateTime lastEventAt) { }
    record InboxEntry(String eventId, String payloadHash) { }
    record ProjectionIdentity(long userId, long problemId, LocalDateTime createdAt, long sequence, long round) { }
    record RebuildReceipt(long expectedGeneration, long generation, long targetSequence) { }

    int ensureCheckpoint(@Param("contestId") Long contestId);

    Checkpoint checkpoint(@Param("contestId") Long contestId);

    Checkpoint lockCheckpoint(@Param("contestId") Long contestId);

    InboxEntry inboxEntry(@Param("contestId") Long contestId, @Param("sequence") long sequence);

    ProjectionIdentity identity(@Param("contestId") Long contestId, @Param("submissionId") Long submissionId);

    int insertFact(@Param("event") Event event);

    int updateFact(@Param("event") Event event);

    int recordEvent(@Param("event") Event event, @Param("hash") String hash);

    List<Long> sequencesAfter(@Param("contestId") Long contestId, @Param("applied") long applied);

    int advance(@Param("event") Event event, @Param("applied") long applied, @Param("occurred") LocalDateTime occurred);

    int observe(@Param("progress") Progress progress, @Param("generation") long generation,
                @Param("checked") LocalDateTime checked);

    int markUnavailable(@Param("contestId") Long contestId);

    int deleteProjection(@Param("contestId") Long contestId);

    int deleteInbox(@Param("contestId") Long contestId);

    int resetCheckpoint(@Param("progress") Progress progress, @Param("generation") long generation,
                        @Param("checked") LocalDateTime checked);

    int recordRebuild(@Param("contestId") Long contestId, @Param("requestId") String requestId,
                      @Param("expected") long expected, @Param("generation") long generation,
                      @Param("targetSequence") long targetSequence);

    RebuildReceipt rebuildReceipt(@Param("contestId") Long contestId, @Param("requestId") String requestId);

    List<SubmissionFacts.Summary> window(@Param("query") Query query, @Param("limit") int limit);
}
