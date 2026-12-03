package com.example.contest.controller;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import com.example.pojo.vo.ContestDetailVO;
import com.example.pojo.vo.ContestProblemVO;
import com.example.pojo.vo.ContestSummaryVO;
import com.example.pojo.vo.LeaderboardVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.common.web.auth.RequireRole;
import com.example.contest.service.ContestRegistrationService;
import com.example.contest.service.ContestService;
import com.example.contest.service.LeaderboardService;
import com.example.common.problem.ProblemCatalogDirectory;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.pojo.dto.ProblemPageViewerDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 学生视角的竞赛接口。
 *
 * <p>竞赛列表、详情与榜单允许匿名访问，因此类上不能声明 {@link RequireRole}；
 * 报名与竞赛内题目页单独标注，由拦截器强制要求登录。控制器只做参数透传，
 * 具体的可见性、报名窗口与榜单计算全部由服务层负责。</p>
 */
@RestController
@RequestMapping("/api/contests")
@RequiredArgsConstructor
public class ContestController {
    private final ContestService contestService;
    private final ContestRegistrationService registrationService;
    private final LeaderboardService leaderboardService;
    private final ProblemCatalogDirectory problemCatalog;
    private final CurrentUserAccess currentUser;

    /** 查询当前可见的已发布竞赛，附带调用者的报名状态。 */
    @GetMapping
    public Result<List<ContestSummaryVO>> listContests() {
        return Result.success(contestService.listVisible());
    }

    /** 查询竞赛详情；赛前对非教师调用者隐藏题目列表。 */
    @GetMapping("/{contestId}")
    public Result<ContestDetailVO> getContest(@PathVariable("contestId") Long contestId) {
        return Result.success(contestService.getDetail(contestId));
    }

    /** 报名参赛，重复报名保持幂等。 */
    @PostMapping("/{contestId}/registration")
    @RequireRole
    public Result<Boolean> register(@PathVariable("contestId") Long contestId) {
        return Result.success(registrationService.register(contestId));
    }

    /** 分页查询竞赛榜单，允许匿名访问，仅暴露昵称。 */
    @GetMapping("/{contestId}/leaderboard")
    public Result<LeaderboardVO> getLeaderboard(
            @PathVariable("contestId") Long contestId,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "50") int pageSize
    ) {
        return Result.success(leaderboardService.getLeaderboard(contestId, page, pageSize));
    }

    /**
     * 竞赛内题目页的数据来源。
     *
     * <p>先通过竞赛详情确认题目确实属于本竞赛：服务层已完成 404 与赛前隐藏判断，
     * 题目列表为空时说明当前调用者还不能看到题目集，直接按不存在处理。</p>
     */
    @GetMapping("/{contestId}/problems/{problemId}")
    @RequireRole
    public Result<ProblemDetailVO> getContestProblem(
            @PathVariable("contestId") Long contestId,
            @PathVariable("problemId") String problemId
    ) {
        ContestDetailVO contest = contestService.getDetail(contestId);
        List<ContestProblemVO> problems = contest.getProblems();
        boolean belongsToContest = problems != null && problems.stream()
                .anyMatch(problem -> problemId.equals(problem.getProblemKey()));
        if (!belongsToContest) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
        var viewer = currentUser.requireCurrentUser();
        return Result.success(problemCatalog.contestPage(problemId, new ProblemPageViewerDTO(viewer.userId(), viewer.isTeacher())));
    }
}
