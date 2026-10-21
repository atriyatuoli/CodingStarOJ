package com.example.server.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.common.web.auth.RequireRole;
import com.example.server.service.ProblemTestCaseService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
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

    @GetMapping
    public Result<List<ProblemTestCaseAdminVO>> list(@PathVariable("problemKey") String problemKey) {
        return Result.success(testCaseService.list(problemKey));
    }

    @PostMapping
    public ResponseEntity<Result<ProblemTestCaseAdminVO>> create(
            @PathVariable("problemKey") String problemKey,
            @RequestBody SaveProblemTestCaseDTO request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Result.success(testCaseService.create(problemKey, request)));
    }

    @PutMapping("/{caseIndex}")
    public Result<ProblemTestCaseAdminVO> update(
            @PathVariable("problemKey") String problemKey,
            @PathVariable("caseIndex") int caseIndex,
            @RequestBody SaveProblemTestCaseDTO request
    ) {
        return Result.success(testCaseService.update(problemKey, caseIndex, request));
    }

    @DeleteMapping("/{caseIndex}")
    public Result<Void> delete(
            @PathVariable("problemKey") String problemKey,
            @PathVariable("caseIndex") int caseIndex
    ) {
        testCaseService.delete(problemKey, caseIndex);
        return Result.success();
    }
}
