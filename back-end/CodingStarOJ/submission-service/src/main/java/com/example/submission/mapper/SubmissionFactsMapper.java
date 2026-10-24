package com.example.submission.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.time.LocalDateTime;
import com.example.pojo.submission.SubmissionFacts;

/** Queries owned exclusively by the submission domain. */
public interface SubmissionFactsMapper {
    List<Long> solved(@Param("userId") Long userId, @Param("problemIds") List<Long> problemIds);
    List<SubmissionFacts.WrongSample> wrongSamples(@Param("problemId") Long problemId, @Param("limit") int limit);
    List<SubmissionFacts.Summary> summaries(@Param("submissionIds") List<Long> submissionIds);
    List<SubmissionFacts.Summary> contestRows(@Param("contestId") Long contestId,
                                             @Param("startAt") LocalDateTime startAt,
                                             @Param("endAt") LocalDateTime endAt, @Param("limit") int limit);
}
