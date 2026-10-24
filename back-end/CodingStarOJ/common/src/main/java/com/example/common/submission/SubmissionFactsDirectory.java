package com.example.common.submission;

import java.util.Collection;
import java.util.Set;
import java.time.LocalDateTime;
import java.util.List;
import com.example.pojo.submission.SubmissionFacts;

/** Submission-owned read facts; consumers never read submission tables. */
public interface SubmissionFactsDirectory {
    static com.example.common.exception.BusinessException unavailable() {
        return new com.example.common.exception.BusinessException(503,"SUBMISSION_FACTS_UNAVAILABLE");
    }
    Set<Long> solvedProblemIds(Long userId, Collection<Long> problemIds);
    List<SubmissionFacts.WrongSample> wrongSamples(Long problemId, int limit);
    SubmissionFacts.Summaries summaries(Collection<Long> submissionIds);
    SubmissionFacts.ContestSnapshot contestSnapshot(Long contestId, LocalDateTime startAt, LocalDateTime endAt);
}
