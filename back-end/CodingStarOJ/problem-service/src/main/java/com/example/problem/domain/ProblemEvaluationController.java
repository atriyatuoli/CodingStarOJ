package com.example.problem.domain;

import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1/problems")
@RequiredArgsConstructor
public class ProblemEvaluationController {
    private final LocalProblemEvaluationDirectory directory;

    @GetMapping("/{problemKey}/readiness")
    public Result<com.example.pojo.vo.ProblemReadinessVO> readiness(
            @PathVariable @Size(max = 64) @Pattern(regexp = "(?:P[0-9]{5}|[a-z0-9]+(?:-[a-z0-9]+)*)") String problemKey) {
        return Result.success(directory.readiness(problemKey));
    }

    @GetMapping("/ids/{problemId}/readiness")
    public Result<com.example.pojo.vo.ProblemReadinessVO> readinessById(
            @PathVariable @jakarta.validation.constraints.Positive Long problemId) {
        return Result.success(directory.readinessById(problemId));
    }

    @GetMapping("/ids/{problemId}/facts")
    public Result<ProblemFactsVO> factsById(@PathVariable @jakarta.validation.constraints.Positive Long problemId) {
        return Result.success(directory.getFactsById(problemId));
    }

    @GetMapping("/{problemKey}/facts")
    public Result<ProblemFactsVO> facts(
            @PathVariable @Size(max = 64) @Pattern(regexp = "(?:P[0-9]{5}|[a-z0-9]+(?:-[a-z0-9]+)*)") String problemKey) {
        return Result.success(directory.getFacts(problemKey));
    }

    @PostMapping("/{problemKey}/evaluations")
    public Result<ProblemEvaluationVO> capture(
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
            @PathVariable @Size(max = 64) @Pattern(regexp = "(?:P[0-9]{5}|[a-z0-9]+(?:-[a-z0-9]+)*)") String problemKey) {
        requireEvaluationAccess(caller);
        return Result.success(directory.capture(problemKey));
    }

    @GetMapping("/evaluations/{evaluationVersion}")
    public Result<ProblemEvaluationVO> evaluation(
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller,
            @PathVariable @Pattern(regexp = "[a-f0-9]{64}") String evaluationVersion) {
        requireEvaluationAccess(caller);
        return Result.success(directory.getEvaluation(evaluationVersion));
    }

    private void requireEvaluationAccess(String caller) {
        if (!java.util.Set.of("oj-core", "oj-submission", "oj-problem").contains(caller)) {
            throw new BusinessException(403, "PROBLEM_EVALUATION_FORBIDDEN");
        }
    }
}
