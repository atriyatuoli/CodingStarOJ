package com.example.submission.leaderboard;

import com.example.submission.mapper.LeaderboardEventMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** Append the fact and advance its contest sequence in the caller's submission transaction. */
@Service
@RequiredArgsConstructor
public class LeaderboardEventStore {
    private final LeaderboardEventMapper events;
    private final Clock clock;

    public void append(Long submissionId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Leaderboard event requires the submission transaction");
        }
        var raw = events.fact(submissionId);
        if (raw == null) return; // Public-library submissions and teacher trials are excluded.
        var fact = LeaderboardEventRow.visible(raw);
        events.ensureStream(fact.contestId(), UUID.randomUUID().toString());
        var stream = events.lockStream(fact.contestId());
        long sequence = stream.lastSequence() + 1;
        var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        events.insertEvent(fact, sequence, UUID.randomUUID().toString(), stream.epoch(), now);
        events.advanceStream(fact.contestId(), sequence);
    }
}
