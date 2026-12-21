package com.example.submission.facts;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.coach.CoachSubmission;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequiredArgsConstructor
public class CoachSubmissionController {
    private final CoachSubmissionService coach;

    @GetMapping("/internal/coach/submissions/{submissionId}")
    public Result<CoachSubmission> submission(@PathVariable @Positive Long submissionId,
            @RequestParam @Positive Long userId, @RequestParam(defaultValue="false") boolean reference,
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        if (reference && "oj-coach".equals(caller)) return Result.success(coach.reference(submissionId, userId));
        if (!Set.of("oj-coach", "oj-problem").contains(caller)) {
            throw new BusinessException(403, "COACH_ACCESS_DENIED");
        }
        return Result.success(coach.findEligible(submissionId, userId));
    }
}
