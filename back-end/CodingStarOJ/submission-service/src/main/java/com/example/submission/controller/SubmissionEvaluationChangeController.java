package com.example.submission.controller;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.submission.EvaluationChangeCommand;
import com.example.pojo.submission.EvaluationChangeReceipt;
import com.example.submission.service.SubmissionEvaluationChanges;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class SubmissionEvaluationChangeController {
    private final SubmissionEvaluationChanges changes;

    @PostMapping("/internal/v1/submissions/evaluation-changes/prepare")
    public Result<EvaluationChangeReceipt> prepare(@RequestBody @Valid EvaluationChangeCommand command,
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        requireCaller(caller);
        return Result.success(changes.prepare(command));
    }

    @PostMapping("/internal/v1/submissions/evaluation-changes/commit")
    public Result<EvaluationChangeReceipt> commit(@RequestBody @Valid EvaluationChangeCommand command,
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        requireCaller(caller);
        return Result.success(changes.commit(command));
    }

    private void requireCaller(String caller) {
        if (!java.util.Set.of("oj-core","oj-problem").contains(caller)) throw new BusinessException(403,"REJUDGE_CALLER_DENIED");
    }

    @PostMapping("/internal/v1/submissions/evaluation-changes/status")
    public Result<EvaluationChangeReceipt> status(@RequestBody @Valid EvaluationChangeCommand command,
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        requireCaller(caller);
        return Result.success(changes.status(command));
    }
}
