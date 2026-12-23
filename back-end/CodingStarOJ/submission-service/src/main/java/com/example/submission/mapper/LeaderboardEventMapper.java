package com.example.submission.mapper;

import com.example.pojo.submission.LeaderboardEvents;
import com.example.pojo.submission.SubmissionFacts;
import com.example.submission.leaderboard.LeaderboardEventRow;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface LeaderboardEventMapper {
    record Stream(String epoch, long lastSequence) { }
    record Counts(long total, long pending, long recorded) { }

    SubmissionFacts.Summary fact(@Param("submissionId") Long submissionId);
    int ensureStream(@Param("contestId") Long contestId, @Param("epoch") String epoch);
    Stream lockStream(@Param("contestId") Long contestId);
    int insertEvent(@Param("fact") SubmissionFacts.Summary fact, @Param("sequence") long sequence,
                    @Param("eventId") String eventId, @Param("epoch") String epoch, @Param("now") LocalDateTime now);
    int advanceStream(@Param("contestId") Long contestId, @Param("sequence") long sequence);

    Stream stream(@Param("contestId") Long contestId);
    Counts counts(LeaderboardEvents.Query query);
    List<LeaderboardEventRow> replay(@Param("query") LeaderboardEvents.Replay query, @Param("limit") int limit);

    List<LeaderboardEventRow> due(@Param("limit") int limit);
    int claim(@Param("eventId") String eventId, @Param("owner") String owner, @Param("leaseMs") long leaseMs);
    int confirm(@Param("eventId") String eventId, @Param("owner") String owner);
    int defer(@Param("eventId") String eventId, @Param("owner") String owner, @Param("delayMs") long delayMs);
}
