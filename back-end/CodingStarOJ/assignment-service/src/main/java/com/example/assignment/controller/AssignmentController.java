package com.example.assignment.controller;

import com.example.assignment.service.AssignmentService;
import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.dto.AssignmentEditDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.AssignmentVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/coach/assignments")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
public class AssignmentController {
    private final AssignmentService assignments;
    private final CurrentUserAccess access;

    @GetMapping
    public Result<List<AssignmentVO>> list() {
        return Result.success(assignments.list(access.requireCurrentUser().userId()));
    }

    @PostMapping
    public Result<AssignmentVO> create(@RequestBody AssignmentEditDTO edit) {
        return Result.success(assignments.create(access.requireCurrentUser().userId(), edit));
    }

    @PutMapping("/{id}")
    public Result<AssignmentVO> update(@PathVariable long id, @RequestBody AssignmentEditDTO edit) {
        return Result.success(assignments.update(access.requireCurrentUser().userId(), id, edit));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable long id) {
        assignments.delete(access.requireCurrentUser().userId(), id);
        return Result.success();
    }
}
