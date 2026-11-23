package com.example.coach;

import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/coach/assignments")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
class CoachAssignmentController {
    private final CoachAssignments assignments;
    private final CurrentUserAccess access;

    @GetMapping
    Result<List<CoachAssignments.View>> list() {
        return Result.success(assignments.list(access.requireCurrentUser().userId()));
    }

    @PostMapping
    Result<CoachAssignments.View> create(@RequestBody CoachAssignments.Edit edit) {
        return Result.success(assignments.create(access.requireCurrentUser().userId(),edit));
    }

    @PutMapping("/{id}")
    Result<CoachAssignments.View> update(@PathVariable long id, @RequestBody CoachAssignments.Edit edit) {
        return Result.success(assignments.update(access.requireCurrentUser().userId(),id,edit));
    }

    @DeleteMapping("/{id}")
    Result<Void> delete(@PathVariable long id) {
        assignments.delete(access.requireCurrentUser().userId(),id);
        return Result.success();
    }
}
