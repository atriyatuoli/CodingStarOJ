package com.example.pojo.vo;

import java.time.Instant;

/** Public synchronization evidence. No participant identities or internal connection details. */
public record LeaderboardSyncVO(Status status, long generation, long appliedSequence, Long sourceSequence, Long lagEvents,
                                Long pendingCount, long rejudgePending, Instant checkedAt, Instant lastEventAt) {
    public enum Status { UP_TO_DATE, CATCHING_UP, REBUILDING, UNAVAILABLE }
}
