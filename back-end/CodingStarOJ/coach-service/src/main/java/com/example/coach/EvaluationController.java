package com.example.coach;

import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/coach/evaluations")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
class EvaluationController {
    private final Evaluations evaluations;
    private final CurrentUserAccess access;

    @GetMapping
    Result<List<Evaluations.View>> list() {
        return Result.success(evaluations.views(access.requireCurrentUser().userId(), false));
    }

    @PostMapping("/{id}")
    Result<Void> save(@PathVariable String id, @RequestBody Evaluations.Vote vote) {
        evaluations.save(access.requireCurrentUser().userId(), id, vote);
        return Result.success();
    }

    @GetMapping("/export")
    Result<List<Evaluations.View>> export() {
        return Result.success(evaluations.views(access.requireCurrentUser().userId(), true));
    }
}
