package com.example.contest.service;

import com.example.pojo.dto.SaveContestDTO;
import com.example.pojo.vo.ContestAdminVO;
import com.example.pojo.vo.ContestDetailVO;
import com.example.pojo.vo.ContestSummaryVO;

import java.util.List;

/**
 * Teacher-facing contest orchestration plus the student-facing read model.
 *
 * <p>Lifecycle is {@code DRAFT -> PUBLISHED -> (CANCELLED)}. "Running" and "ended" are
 * derived from the clock, never stored, so a contest can never contradict its own window.</p>
 */
public interface ContestService {
    /** Published contests, newest first, with the caller's registration state. */
    List<ContestSummaryVO> listVisible();

    /** Detail of a published contest. Problems stay empty until the contest starts. */
    ContestDetailVO getDetail(Long contestId);

    /**
     * Admin-endpoint gate: anonymous callers and non-teachers are indistinguishable from a
     * missing resource and must receive 404, never 401/403 or a role hint.
     */
    void requireTeacherAccess();

    List<ContestAdminVO> listForManagement();

    ContestAdminVO getForManagement(Long contestId);

    ContestAdminVO create(SaveContestDTO request);

    /** Drafts accept a full edit; published contests only accept text, window and end time. */
    ContestAdminVO update(Long contestId, SaveContestDTO request);

    ContestAdminVO publish(Long contestId);
    ContestAdminVO publish(Long contestId, String operationId);

    ContestAdminVO cancel(Long contestId);
    ContestAdminVO cancel(Long contestId, String operationId);

    com.example.pojo.vo.ContestOperationVO operation(Long contestId, String operationId);
    com.example.pojo.vo.ContestOperationVO resumeOperation(Long contestId, String operationId);

}
