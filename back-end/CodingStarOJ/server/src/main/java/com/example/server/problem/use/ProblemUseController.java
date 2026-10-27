package com.example.server.problem.use;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.vo.ProblemUseReceipt;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequestMapping("/internal/v1/problem-uses")
@RequiredArgsConstructor
public class ProblemUseController {
    private final LocalProblemUseDirectory uses;

    @GetMapping("/{contestId}/evaluation-barrier")
    public Result<com.example.pojo.vo.ProblemEvaluationBarrierVO> evaluationBarrier(
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
            @PathVariable("contestId") @Positive Long contestId) {
        requireContest(caller);
        return Result.success(uses.evaluationBarrier(contestId));
    }

    @PostMapping("/{contestId}/prepare")
    public Result<ProblemUseReceipt> prepare(@RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
            @PathVariable("contestId") @Positive Long contestId, @RequestBody @Valid ProblemUseCommand command) {
        requireContest(caller);
        return Result.success(uses.prepare(contestId, command));
    }

    @PostMapping("/{contestId}/commit")
    public Result<ProblemUseReceipt> commit(@RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
            @PathVariable("contestId") @Positive Long contestId, @RequestBody @Valid ProblemUseCommand command) {
        requireContest(caller);
        return Result.success(uses.commit(contestId, command));
    }

    @PostMapping("/{contestId}/abort")
    public Result<ProblemUseReceipt> abort(@RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
            @PathVariable("contestId") @Positive Long contestId, @RequestBody @Valid ProblemUseCommand command) {
        requireContest(caller);
        return Result.success(uses.abort(contestId, command));
    }

    private void requireContest(String caller) {
        if (!Set.of("oj-core", "oj-contest").contains(caller)) throw new BusinessException(403, "PROBLEM_USE_FORBIDDEN");
    }
}
