package com.example.submission.facts;

import cn.hutool.core.collection.ListUtil;
import com.example.common.exception.BusinessException;
import com.example.common.submission.SubmissionFactsDirectory;
import com.example.pojo.submission.SubmissionFacts;
import com.example.submission.mapper.SubmissionFactsMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class LocalSubmissionFactsDirectory implements SubmissionFactsDirectory {
    private final SubmissionFactsMapper store;
    private final SubmissionSnapshotStore snapshots;

    @Override
    public Set<Long> solvedProblemIds(Long userId, Collection<Long> problemIds) {
        if (userId == null || userId <= 0) throw new BusinessException(400, "INVALID_SUBMISSION_FACT_QUERY");
        Set<Long> solved = new LinkedHashSet<>();
        try {
            for (List<Long> batch : ListUtil.partition(problemIds.stream().distinct().toList(), SubmissionFacts.MAX_IDS)) {
                List<Long> found = store.solved(userId, batch);
                if (found == null || !batch.containsAll(found)) throw unavailable();
                solved.addAll(found);
            }
            return solved;
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    @Override
    public List<SubmissionFacts.WrongSample> wrongSamples(Long problemId, int limit) {
        if (problemId == null || problemId <= 0 || limit < 1 || limit > 100) {
            throw new BusinessException(400, "INVALID_SUBMISSION_FACT_QUERY");
        }
        try {
            var found = store.wrongSamples(problemId, limit);
            if (found == null || found.size() > limit) throw unavailable();
            long bytes = 0;
            for (var row : found) {
                if (row == null || !problemId.equals(row.problemId()) || row.sourceCode() == null) throw unavailable();
                int size = row.sourceCode().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                if (size > SubmissionFacts.MAX_WRONG_SOURCE_BYTES) throw unavailable();
                bytes += size;
            }
            if (bytes > SubmissionFacts.MAX_WRONG_TOTAL_BYTES) throw unavailable();
            return List.copyOf(found);
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    @Override
    public SubmissionFacts.Summaries summaries(Collection<Long> submissionIds) {
        var ids = submissionIds.stream().distinct().toList();
        var all = new java.util.ArrayList<SubmissionFacts.Summary>();
        Set<Long> missing = new LinkedHashSet<>(ids);
        try {
            for (List<Long> batch : ListUtil.partition(ids, SubmissionFacts.MAX_IDS)) {
                var found = store.summaries(batch);
                if (found == null || found.size() > batch.size()) throw unavailable();
                for (var row : found) {
                    if (row == null || !batch.contains(row.submissionId()) || !missing.remove(row.submissionId())) throw unavailable();
                    all.add(row);
                }
            }
            return new SubmissionFacts.Summaries(ids, all, missing);
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    public SubmissionFacts.ContestPage page(SubmissionFacts.ContestQuery query) {
        try {
            return snapshots.page(query, () -> store.contestRows(query.contestId(), query.startAt(),
                    query.endAt(), SubmissionFacts.MAX_CONTEST_ROWS + 1));
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    @Override
    public SubmissionFacts.ContestSnapshot contestSnapshot(Long contestId, LocalDateTime startAt, LocalDateTime endAt) {
        var first = page(new SubmissionFacts.ContestQuery(contestId, startAt, endAt, null, 0));
        var rows = new java.util.ArrayList<>(first.rows());
        var current = first;
        while (!current.complete()) {
            current = page(new SubmissionFacts.ContestQuery(contestId, startAt, endAt, first.version(), current.nextOffset()));
            rows.addAll(current.rows());
        }
        return new SubmissionFacts.ContestSnapshot(first.version(), first.observedAt(), first.pendingCount(), rows);
    }

    static BusinessException unavailable() {
        return new BusinessException(503, "SUBMISSION_FACTS_UNAVAILABLE");
    }
}
