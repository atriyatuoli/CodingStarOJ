package com.example.server.submission;

import com.example.common.properties.SubmissionServiceProperties;
import com.example.pojo.submission.SubmissionFacts;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/** Short-lived immutable pagination sessions; never a cache of the latest contest result. */
@Component
public class SubmissionSnapshotStore {
    private final Cache<String, Snapshot> snapshots;
    private final Semaphore captures = new Semaphore(2);
    private final Clock clock;

    public SubmissionSnapshotStore(SubmissionServiceProperties properties, Clock clock) {
        org.springframework.util.Assert.isTrue(properties.getSnapshotTtlMs() >= 100
                && properties.getSnapshotTtlMs() <= 300000, "Submission snapshot TTL must be between 100 and 300000 ms");
        this.clock = clock;
        snapshots = Caffeine.newBuilder().expireAfterWrite(Duration.ofMillis(properties.getSnapshotTtlMs()))
                .maximumWeight(100000).weigher((String key, Snapshot value) -> 1000 + value.rows().size()).build();
    }

    public SubmissionFacts.ContestPage page(SubmissionFacts.ContestQuery query,
                                           Supplier<List<SubmissionFacts.Summary>> read) {
        if (!query.isValidWindow()) throw LocalSubmissionFactsDirectory.unavailable();
        String version = query.version();
        Snapshot snapshot;
        if (version == null) {
            if (!captures.tryAcquire()) throw LocalSubmissionFactsDirectory.unavailable();
            try {
                Instant observedAt = clock.instant();
                List<SubmissionFacts.Summary> rows = read.get();
                if (rows == null || rows.size() > SubmissionFacts.MAX_CONTEST_ROWS) {
                    throw LocalSubmissionFactsDirectory.unavailable();
                }
                snapshot = new Snapshot(query.contestId(), query.startAt(), query.endAt(), observedAt,
                        List.copyOf(rows), rows.stream().filter(SubmissionFacts.Summary::evaluationPending).count());
                version = UUID.randomUUID().toString();
                snapshots.put(version, snapshot);
            } finally {
                captures.release();
            }
        } else {
            snapshot = snapshots.getIfPresent(version);
        }
        if (snapshot == null || !snapshot.contestId().equals(query.contestId())
                || !snapshot.startAt().equals(query.startAt()) || !snapshot.endAt().equals(query.endAt())
                || query.offset() > snapshot.rows().size() || query.offset() % SubmissionFacts.PAGE_SIZE != 0) {
            throw LocalSubmissionFactsDirectory.unavailable();
        }
        int next = Math.min(query.offset() + SubmissionFacts.PAGE_SIZE, snapshot.rows().size());
        return new SubmissionFacts.ContestPage(1, query.contestId(), query.startAt(), query.endAt(), version,
                snapshot.observedAt(), query.offset(), next, snapshot.rows().size(), snapshot.pendingCount(),
                next == snapshot.rows().size(), snapshot.rows().subList(query.offset(), next));
    }

    private record Snapshot(Long contestId, java.time.LocalDateTime startAt, java.time.LocalDateTime endAt,
                            Instant observedAt, List<SubmissionFacts.Summary> rows, long pendingCount) { }
}
