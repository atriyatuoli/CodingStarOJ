package com.example.problem.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.common.web.auth.RequireRole;
import com.example.problem.service.ProblemTestCaseService;
import com.example.problem.config.SolutionVerificationExecutor;
import org.springframework.web.context.request.async.DeferredResult;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/problems/{problemKey}/test-cases")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
public class ProblemTestCaseAdminController {
    private final ProblemTestCaseService testCaseService;
    private final SolutionVerificationExecutor verificationExecutor;

    @GetMapping
    public Result<List<ProblemTestCaseAdminVO>> list(@PathVariable("problemKey") String problemKey) {
        return Result.success(testCaseService.list(problemKey));
    }

    @GetMapping("/{caseIndex}")
    public Result<ProblemTestCaseAdminVO> detail(@PathVariable("problemKey") String problemKey,
                                               @PathVariable("caseIndex") int caseIndex) {
        return Result.success(testCaseService.detail(problemKey, caseIndex));
    }

    @PostMapping
    public DeferredResult<ResponseEntity<Result<ProblemTestCaseAdminVO>>> create(
            @PathVariable("problemKey") String problemKey,
            @RequestBody SaveProblemTestCaseDTO request
    ) {
        return verificationExecutor.submit(() -> verifiedResponse(testCaseService.create(problemKey, request), 201));
    }

    @PutMapping("/{caseIndex}")
    public DeferredResult<ResponseEntity<Result<ProblemTestCaseAdminVO>>> update(
            @PathVariable("problemKey") String problemKey,
            @PathVariable("caseIndex") int caseIndex,
            @RequestBody SaveProblemTestCaseDTO request
    ) {
        return verificationExecutor.submit(() -> verifiedResponse(testCaseService.update(problemKey, caseIndex, request), 200));
    }

    private ResponseEntity<Result<ProblemTestCaseAdminVO>> verifiedResponse(ProblemTestCaseAdminVO result, int successStatus) {
        boolean awaitingActivation = result.getOperation() != null && !result.getOperation().effective();
        return ResponseEntity.status(awaitingActivation ? 202 : successStatus).body(Result.success(result));
    }

    @DeleteMapping("/{caseIndex}")
    public ResponseEntity<Result<com.example.pojo.vo.ProblemEvaluationChangeVO>> delete(
            @PathVariable("problemKey") String problemKey,
            @PathVariable("caseIndex") int caseIndex,
            @org.springframework.web.bind.annotation.RequestHeader(name="Idempotency-Key",required=false) String operationId
    ) {
        var operation=testCaseService.delete(problemKey,caseIndex,operationId);
        return ResponseEntity.status(operation.effective() ? 200 : 202).body(Result.success(operation));
    }
}
