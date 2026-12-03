package com.example.problem.controller;

import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemEvaluationChangeVO;
import com.example.problem.domain.change.ProblemEvaluationChanges;
import com.example.problem.domain.change.ProblemEvaluationChangeCoordinator;
import com.example.problem.service.ProblemService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/problems/{problemKey}/evaluation-changes")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
public class ProblemEvaluationChangeController {
    private final ProblemEvaluationChanges changes;
    private final ProblemEvaluationChangeCoordinator coordinator;
    private final ProblemService problems;
    private final CurrentUserAccess users;

    @GetMapping("/{operationId}")
    public Result<ProblemEvaluationChangeVO> get(@PathVariable("problemKey") String key,@PathVariable("operationId") String id) {
        users.requireCurrentUser();
        return Result.success(changes.get(problems.getProblemEntityIncludingArchived(key).getId(),id));
    }
    @GetMapping("/latest")
    public Result<ProblemEvaluationChangeVO> latest(@PathVariable("problemKey") String key) {
        users.requireCurrentUser();
        return Result.success(changes.latest(problems.getProblemEntityIncludingArchived(key).getId()));
    }
    @PostMapping("/{operationId}/resume")
    public Result<ProblemEvaluationChangeVO> resume(@PathVariable("problemKey") String key,@PathVariable("operationId") String id) {
        Long problemId=problems.getProblemEntityIncludingArchived(key).getId();
        users.requireCurrentUser();
        changes.get(problemId,id);
        coordinator.resume(id);
        return Result.success(changes.get(problemId,id));
    }
}
