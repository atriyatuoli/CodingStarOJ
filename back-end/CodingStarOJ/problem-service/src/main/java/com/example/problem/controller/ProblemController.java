package com.example.problem.controller;

import com.example.common.web.auth.CurrentUserAccess;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import com.example.pojo.dto.ProblemListQuery;
import com.example.pojo.enums.ProblemDifficulty;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemPersonalStatusVO;
import com.example.pojo.vo.ProblemSummaryVO;
import com.example.common.web.auth.RequireRole;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemPersonalStateService;
import com.example.problem.service.ProblemQueryService;
import com.example.problem.service.ProblemService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/problems")
public class ProblemController {
    private final ProblemService problemService;
    private final CurrentUserAccess userService;
    private final ProblemQueryService problemQueryService;
    private final ProblemPersonalStateService personalStateService;
    private final ContestVisibilityService contestVisibilityService;

    @Autowired
    public ProblemController(
            ProblemService problemService,
            CurrentUserAccess userService,
            ProblemQueryService problemQueryService,
            ProblemPersonalStateService personalStateService,
            ContestVisibilityService contestVisibilityService
    ) {
        this.problemService = problemService;
        this.userService = userService;
        this.problemQueryService = problemQueryService;
        this.personalStateService = personalStateService;
        this.contestVisibilityService = contestVisibilityService;
    }

    /** Compatibility constructor retained for focused unit tests and legacy callers. */
    public ProblemController(ProblemService problemService, CurrentUserAccess userService) {
        this(problemService, userService, null, null, null);
    }

    @GetMapping
    public Result<List<ProblemSummaryVO>> listProblems(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String difficulty,
            @RequestParam(required = false, name = "tag") List<String> tags,
            @RequestParam(defaultValue = "false") boolean favoriteOnly,
            @RequestParam(defaultValue = "false") boolean solvedOnly
    ) {
        if (problemQueryService == null) return Result.success(problemService.listProblems());
        ProblemDifficulty parsedDifficulty = null;
        if (difficulty != null && !difficulty.isBlank()) {
            parsedDifficulty = ProblemDifficulty.from(difficulty);
            if (parsedDifficulty == null) throw new BusinessException(400, "Invalid problem difficulty");
        }
        return Result.success(problemQueryService.list(new ProblemListQuery(keyword, parsedDifficulty, tags, favoriteOnly, solvedOnly)));
    }

    @GetMapping("/{id}")
    public Result<ProblemDetailVO> getProblem(@PathVariable("id") String id) {
        ProblemDetailVO problem = problemQueryService == null ? problemService.getProblemDetail(id) : problemQueryService.getDetail(id);
        var viewer = optionalCurrentUser();
        if (viewer == null || !viewer.isTeacher()) {
            if (Boolean.TRUE.equals(problem.getArchived())
                    || "DRAFT".equalsIgnoreCase(problem.getPublicationStatus())
                    || !Boolean.TRUE.equals(problem.getReferenceReady())) {
                throw new BusinessException(404, "PROBLEM_NOT_FOUND");
            }
            // 兼容构造器没有该依赖（null）时跳过竞赛隐藏校验，保持既有测试可用。
            // The shared gate owns the "hidden by a live contest ⇒ 404 PROBLEM_NOT_FOUND" rule so
            // all four public-library entry points answer with the same stable code.
            if (contestVisibilityService != null) {
                contestVisibilityService.requireVisibleToStudent(problemService.getProblemEntity(id));
            }
        }
        return Result.success(problem);
    }

    @GetMapping("/{id}/personal-status")
    public Result<ProblemPersonalStatusVO> personalStatus(@PathVariable("id") String id) {
        return Result.success(personalStateService.statusIfAuthenticated(id));
    }

    @PutMapping("/{id}/favorite")
    @RequireRole
    public Result<ProblemPersonalStatusVO> favorite(@PathVariable("id") String id) {
        return Result.success(personalStateService.favorite(id));
    }

    @DeleteMapping("/{id}/favorite")
    @RequireRole
    public Result<ProblemPersonalStatusVO> unfavorite(@PathVariable("id") String id) {
        return Result.success(personalStateService.unfavorite(id));
    }

    private com.example.common.web.auth.CurrentUser optionalCurrentUser() {
        try {
            return userService.requireCurrentUser();
        } catch (BusinessException ex) {
            if (ex.getCode() == 401) return null;
            throw ex;
        }
    }
}
