package com.example.submission.controller;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.submission.RejudgeReceipt;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.submission.service.RejudgeRequestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RejudgeController {
    private final RejudgeRequestService requests;

    @PostMapping("/internal/v1/submissions/rejudges")
    public Result<RejudgeReceipt> apply(@RequestBody @Valid RejudgeTerminalCommand command,
                                        @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        if (!java.util.Set.of("oj-core","oj-contest").contains(caller)) throw new BusinessException(403,"REJUDGE_CALLER_DENIED");
        return Result.success(requests.apply(command));
    }
}
