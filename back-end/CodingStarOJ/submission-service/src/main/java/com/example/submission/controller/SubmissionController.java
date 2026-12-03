package com.example.submission.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.dto.MySubmissionQueryDTO;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.pojo.vo.MySubmissionPageVO;
import com.example.pojo.vo.SubmissionVO;
import com.example.submission.service.SubmissionService;
import com.example.common.web.auth.RequireRole;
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

    /**
     * 当前登录用户自己的提交历史，服务端分页。
     *
     * <p>映射必须放在 {@code /{id}} 之前没有意义——Spring 总是优先精确字面量路径，
     * {@code /mine} 不会被 {@code /{id}} 当成 id 捕获；这里的顺序只是可读性。</p>
     */
    @GetMapping("/mine")
    public Result<MySubmissionPageVO> listMine(MySubmissionQueryDTO query) {
        return Result.success(submissionService.listMine(query));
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
