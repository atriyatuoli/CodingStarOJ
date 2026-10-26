package com.example.server.service;

import com.example.pojo.entity.ProblemEntity;

import java.util.Collection;
import java.util.Set;

/**
 * Single gatekeeper for "a problem belongs to a live contest".
 *
 * <p>Problem visibility used to be checked in four places with slightly different rules. This
 * service owns the contest part of that decision so the library list, the problem detail
 * endpoint, the personal-state endpoint and submission admission cannot drift apart.</p>
 */
public interface ContestVisibilityService {
    /** Problem ids hidden from the public library right now, restricted to the given ids. */
    Set<Long> hiddenProblemIds(Collection<Long> problemIds);

    boolean isHiddenFromLibrary(Long problemId);

    /**
     * @throws com.example.common.exception.BusinessException 404 when a non-teacher caller must not
     *         see the problem, including while a live contest owns it
     */
    void requireVisibleToStudent(ProblemEntity problem);

    /**
     * Guards samples, limits and publication state of a problem that a live contest depends on.
     * Test cases and reference solutions are intentionally editable during a live contest.
     *
     * @throws com.example.common.exception.BusinessException 409 while the field is protected
     */
    void requireProblemMetadataWritable(Long problemId);

    /** Only unresolved use reservations temporarily block executable data changes. */
    void requireEvaluationWritable(Long problemId);

    /**
     * Called after test cases or a reference solution of a problem were saved. Every not-yet-ended
     * contest referencing that problem resets and rejudges its own submissions for the problem, so
     * the corrected judging data is reflected in the leaderboard.
     */
    void rejudgeProblemSubmissions(Long problemId);
}
