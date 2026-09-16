package com.example.server.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.pojo.vo.SubmissionVO;
import com.example.server.service.SubmissionService;
import com.example.server.auth.RequireRole;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/submissions")
@RequiredArgsConstructor
@RequireRole
public class SubmissionController {
    private final SubmissionService submissionService;

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Result<CreateSubmissionVO> submit(@RequestBody CreateSubmissionDTO request) {
        return Result.success(submissionService.submit(request));
    }

    @GetMapping("/{id}")
    public Result<SubmissionVO> getSubmission(@PathVariable("id") Long id) {
        return Result.success(submissionService.getSubmission(id));
    }

    @GetMapping
    public Result<List<SubmissionVO>> listSubmissions() {
        return Result.success(submissionService.listRecent());
    }
}
