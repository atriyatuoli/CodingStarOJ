package com.example.contest.leaderboard;

import com.example.common.exception.BusinessException;
import com.example.contest.mapper.LeaderboardProjectionMapper;
import com.example.pojo.dto.LeaderboardRebuildDTO;
import com.example.pojo.submission.LeaderboardEvents;
import com.example.pojo.submission.SubmissionFacts;
import com.example.pojo.vo.LeaderboardRebuildVO;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Service
public class LeaderboardProjectionStore {
    private final LeaderboardProjectionMapper projections;
    private final TransactionTemplate reads;
    private final TransactionTemplate writes;

    public LeaderboardProjectionStore(LeaderboardProjectionMapper projections, PlatformTransactionManager manager) {
        this.projections = projections;
        reads = new TransactionTemplate(manager);
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        writes = new TransactionTemplate(manager);
        writes.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public record Snapshot(String epoch, long applied, long generation, boolean rebuilding, Instant lastEventAt,
                           List<SubmissionFacts.Summary> rows) { }

    /** The inbox, current facts and contiguous checkpoint commit before the delivery is acknowledged. */
    public boolean apply(LeaderboardEvents.Event event, String hash, Long expectedGeneration) {
        return Boolean.TRUE.equals(writes.execute(status -> {
            projections.ensureCheckpoint(event.contestId());
            var head = projections.lockCheckpoint(event.contestId());
            if (expectedGeneration != null && expectedGeneration != head.generation()) return false;
            if (head.epoch() != null && !head.epoch().equals(event.epoch())) {
                throw new IllegalArgumentException("Leaderboard epoch requires a verified rebuild");
            }

            var entry = projections.inboxEntry(event.contestId(), event.sequence());
            if (entry == null) {
                applyFact(event);
                try {
                    projections.recordEvent(event, hash);
                } catch (DuplicateKeyException conflict) {
                    // The contest checkpoint is locked and this sequence is new. Another
                    // sequence already owns the event ID, so retrying cannot apply this payload.
                    throw new IllegalArgumentException("Conflicting leaderboard event identity", conflict);
                }
            } else if (!event.eventId().equals(entry.eventId()) || !hash.equals(entry.payloadHash())) {
                throw new IllegalArgumentException("Conflicting leaderboard event identity");
            }

            long applied = head.applied();
            for (long next : projections.sequencesAfter(event.contestId(), applied)) {
                if (next != applied + 1) break;
                applied = next;
            }
            projections.advance(event, applied, LocalDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC));
            return true;
        }));
    }

    private void applyFact(LeaderboardEvents.Event event) {
        var fact = event.fact();
        var previous = projections.identity(event.contestId(), fact.submissionId());
        if (previous == null) {
            projections.insertFact(event);
            return;
        }
        if (previous.userId() != fact.userId() || previous.problemId() != fact.problemId()
                || !previous.createdAt().equals(fact.createdAt())) {
            throw new IllegalArgumentException("Conflicting leaderboard submission identity");
        }
        if (event.sequence() > previous.sequence() && fact.evaluationRound() >= previous.round()) {
            projections.updateFact(event);
        }
    }

    public record Cursor(String epoch, long applied, long generation) { }

    public Cursor cursor(Long contestId) {
        var head = projections.checkpoint(contestId);
        return head == null ? new Cursor(null, 0, 0) : new Cursor(head.epoch(), head.applied(), head.generation());
    }

    public void observed(LeaderboardEvents.Progress progress, long generation) {
        writes.executeWithoutResult(status -> {
            projections.ensureCheckpoint(progress.contestId());
            projections.observe(progress, generation, LocalDateTime.ofInstant(progress.observedAt(), ZoneOffset.UTC));
        });
    }

    public void unavailable(Long contestId) {
        projections.markUnavailable(contestId);
    }

    /** Clears only the reconstructable contest read model; generation fences any in-flight replay. */
    public LeaderboardRebuildVO rebuild(LeaderboardEvents.Progress progress, LeaderboardRebuildDTO request) {
        return writes.execute(status -> {
            Long contestId = progress.contestId();
            projections.ensureCheckpoint(contestId);
            var head = projections.lockCheckpoint(contestId);
            var receipt = replayed(contestId, request);
            if (receipt != null) return receipt;
            if (head.generation() != request.expectedGeneration()) {
                throw new BusinessException(409, "LEADERBOARD_REBUILD_STALE");
            }
            long generation = head.generation() + 1;
            projections.deleteProjection(contestId);
            projections.deleteInbox(contestId);
            projections.resetCheckpoint(progress, generation, LocalDateTime.ofInstant(progress.observedAt(), ZoneOffset.UTC));
            String requestId = request.requestId().toString();
            projections.recordRebuild(contestId, requestId, request.expectedGeneration(), generation, progress.sequence());
            return new LeaderboardRebuildVO(requestId, generation, progress.sequence());
        });
    }

    public LeaderboardRebuildVO replayed(Long contestId, LeaderboardRebuildDTO request) {
        String requestId = request.requestId().toString();
        var receipt = projections.rebuildReceipt(contestId, requestId);
        if (receipt == null) return null;
        if (request.expectedGeneration() != receipt.expectedGeneration()) {
            throw new BusinessException(409, "LEADERBOARD_REBUILD_REQUEST_CONFLICT");
        }
        return new LeaderboardRebuildVO(requestId, receipt.generation(), receipt.targetSequence());
    }

    public Snapshot snapshot(LeaderboardEvents.Query query) {
        return reads.execute(status -> {
            var head = projections.checkpoint(query.contestId());
            var rows = projections.window(query, SubmissionFacts.MAX_CONTEST_ROWS + 1);
            if (rows.size() > SubmissionFacts.MAX_CONTEST_ROWS) {
                throw new BusinessException(503, "LEADERBOARD_CAPACITY_EXCEEDED");
            }
            if (head == null) return new Snapshot(null, 0, 0, false, null, rows);
            var last = head.lastEventAt();
            return new Snapshot(head.epoch(), head.applied(), head.generation(), head.rebuilding(),
                    last == null ? null : last.toInstant(ZoneOffset.UTC), rows);
        });
    }
}
