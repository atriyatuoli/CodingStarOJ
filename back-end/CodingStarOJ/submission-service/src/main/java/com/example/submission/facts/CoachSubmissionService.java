package com.example.submission.facts;

import com.example.common.exception.BusinessException;
import com.example.pojo.coach.CoachSubmission;
import com.example.pojo.enums.Language;
import com.example.submission.mapper.SubmissionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class CoachSubmissionService {
    private final SubmissionMapper submissions;

    CoachSubmission findEligible(Long submissionId, Long userId) {
        return lookup(submissionId, userId, true);
    }

    CoachSubmission reference(Long submissionId, Long userId) {
        return lookup(submissionId, userId, false);
    }

    private CoachSubmission lookup(Long submissionId, Long userId, boolean requireWa) {
        var row = submissions.selectById(submissionId);
        if (row == null || !userId.equals(row.getUserId()) || row.getContestId() != null
                || !Boolean.FALSE.equals(row.getTestSubmission()) || !"FINISHED".equals(row.getStatus())
                || (requireWa && !"WRONG_ANSWER".equals(row.getVerdict()))
                || (row.getEvaluationVersion() != null && !row.getEvaluationVersion().matches("[a-f0-9]{64}"))
                || row.getSourceCode() == null || row.getSourceCode().isBlank()) {
            throw new BusinessException(404, "COACH_SUBMISSION_UNAVAILABLE");
        }
        return new CoachSubmission(userId, row.getProblemId(), row.getEvaluationVersion(),
                row.getSourceCode(), Language.valueOf(row.getLanguage()));
    }
}
