package com.example.problem.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.ProblemMetadataDTO;
import com.example.pojo.dto.SaveProblemDTO;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.ProblemAdminSummaryVO;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemMetadataVO;
import com.example.common.web.auth.RequireRole;
import com.example.problem.service.ProblemMetadataService;
import com.example.problem.service.ProblemQueryService;
import com.example.problem.service.ProblemService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/problems")
@RequireRole(UserRole.TEACHER)
@RequiredArgsConstructor
public class ProblemAdminController {
    private final ProblemService problemService;
    private final ProblemMetadataService metadataService;
    private final ProblemQueryService problemQueryService;

    @GetMapping
    public Result<List<ProblemAdminSummaryVO>> list() {
        List<ProblemAdminSummaryVO> problems = problemService.listProblemsForManagement();
        problems.forEach(problemQueryService::enrichAdminSummary);
        return Result.success(problems);
    }

    @GetMapping("/{problemKey}")
    public Result<ProblemAdminVO> get(@PathVariable("problemKey") String problemKey) {
        ProblemAdminVO result = problemService.getProblemForManagement(problemKey);
        problemQueryService.enrichAdmin(result);
        return Result.success(result);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result<ProblemAdminVO> create(@RequestBody SaveProblemDTO request) {
        ProblemAdminVO result = problemService.createProblem(request);
        problemQueryService.enrichAdmin(result);
        return Result.success(result);
    }

    @PutMapping("/{problemKey}")
    public Result<ProblemAdminVO> update(
            @PathVariable("problemKey") String problemKey,
            @RequestBody SaveProblemDTO request
    ) {
        ProblemAdminVO result = problemService.updateProblem(problemKey, request);
        problemQueryService.enrichAdmin(result);
        return Result.success(result);
    }

    @PutMapping("/{problemKey}/metadata")
    public Result<ProblemMetadataVO> updateMetadata(
            @PathVariable("problemKey") String problemKey,
            @RequestBody ProblemMetadataDTO request
    ) {
        return Result.success(metadataService.updateMetadata(problemKey, request));
    }

    @DeleteMapping("/{problemKey}")
    public Result<Void> archive(@PathVariable("problemKey") String problemKey) {
        problemService.archiveProblem(problemKey);
        return Result.success();
    }

    @PostMapping("/{problemKey}/restore")
    public Result<ProblemAdminVO> restore(@PathVariable("problemKey") String problemKey) {
        ProblemAdminVO result = problemService.restoreProblem(problemKey);
        problemQueryService.enrichAdmin(result);
        return Result.success(result);
    }
}

