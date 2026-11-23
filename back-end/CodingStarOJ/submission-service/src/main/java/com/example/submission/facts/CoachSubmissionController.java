package com.example.submission.facts;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.coach.CoachSubmission;
import com.example.pojo.enums.Language;
import com.example.submission.mapper.SubmissionMapper;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequiredArgsConstructor
public class CoachSubmissionController {
    private final SubmissionMapper submissions;

    @GetMapping("/internal/coach/submissions/{submissionId}")
    public Result<CoachSubmission> submission(@PathVariable @Positive Long submissionId,
            @RequestParam @Positive Long userId, @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        if (!Set.of("oj-coach", "oj-problem").contains(caller)) {
            throw new BusinessException(403, "COACH_ACCESS_DENIED");
        }
        var row = submissions.selectById(submissionId);
        if (row == null || !userId.equals(row.getUserId()) || row.getContestId() != null
                || !Boolean.FALSE.equals(row.getTestSubmission()) || !"FINISHED".equals(row.getStatus())
                || !"WRONG_ANSWER".equals(row.getVerdict())
                || row.getEvaluationVersion() != null && !row.getEvaluationVersion().matches("[a-f0-9]{64}") || row.getSourceCode() == null
                || row.getSourceCode().isBlank()) {
            throw new BusinessException(404, "COACH_SUBMISSION_UNAVAILABLE");
        }
        return Result.success(new CoachSubmission(userId, row.getProblemId(), row.getEvaluationVersion(),
                row.getSourceCode(), Language.valueOf(row.getLanguage())));
    }
}
