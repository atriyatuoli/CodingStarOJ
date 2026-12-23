package com.example.submission.leaderboard;

import com.example.pojo.submission.LeaderboardEvents;
import com.example.pojo.submission.SubmissionFacts;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Flat outbox projection shared by the replay and publication paths. */
public record LeaderboardEventRow(String eventId, Long contestId, String epoch, long sequenceNo,
                                  Long submissionId, Long userId, Long problemId, String status, String verdict,
                                  Long score, Long evaluationRound, LocalDateTime createdAt,
                                  boolean evaluationPending, LocalDateTime occurredAt) {
    public LeaderboardEvents.Event event() {
        var fact = new SubmissionFacts.Summary(submissionId, userId, problemId, contestId, status, verdict, score,
                evaluationRound, createdAt, evaluationPending);
        return new LeaderboardEvents.Event(1, eventId, contestId, epoch, sequenceNo, visible(fact),
                occurredAt.toInstant(ZoneOffset.UTC));
    }

    static SubmissionFacts.Summary visible(SubmissionFacts.Summary fact) {
        if (!fact.evaluationPending()) return fact;
        return new SubmissionFacts.Summary(fact.submissionId(), fact.userId(), fact.problemId(), fact.contestId(),
                "QUEUED", "PENDING", null, fact.evaluationRound(), fact.createdAt(), true);
    }
}
