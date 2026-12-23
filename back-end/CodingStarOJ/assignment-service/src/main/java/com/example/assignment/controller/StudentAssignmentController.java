package com.example.assignment.controller;

import com.example.assignment.service.AssignmentService;
import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.AssignmentStudentVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequireRole(UserRole.STUDENT)
@RequiredArgsConstructor
public class StudentAssignmentController {
    private final AssignmentService assignments;
    private final CurrentUserAccess access;

    @GetMapping("/api/coach/assignments")
    public Result<List<AssignmentStudentVO>> list() {
        return Result.success(assignments.forStudent(access.requireCurrentUser().userId()));
    }
}
