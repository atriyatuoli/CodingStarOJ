package com.example.submission.controller;

import com.example.common.result.Result;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.dto.RetrySubmissionDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.SubmissionExecutionVO;
import com.example.submission.service.SubmissionExecutionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/submissions/{id}")
@RequireRole
@RequiredArgsConstructor
public class SubmissionExecutionController {
    private final SubmissionExecutionService service;

    @GetMapping("/execution")
    public Result<SubmissionExecutionVO> get(@PathVariable Long id) { return Result.success(service.get(id)); }

    @PostMapping("/retry")
    @RequireRole(UserRole.TEACHER)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Result<SubmissionExecutionVO> retry(@PathVariable Long id, @Valid @RequestBody RetrySubmissionDTO request) {
        return Result.success(service.retry(id,request));
    }
}
