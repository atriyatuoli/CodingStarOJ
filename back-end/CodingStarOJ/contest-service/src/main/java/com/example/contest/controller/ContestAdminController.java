package com.example.contest.controller;

import com.example.common.result.Result;
import com.example.pojo.dto.SaveContestDTO;
import com.example.pojo.vo.ContestAdminVO;
import com.example.pojo.vo.LeaderboardVO;
import com.example.contest.service.ContestService;
import com.example.contest.service.LeaderboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 教师视角的竞赛管理接口。
 *
 * <p>整个控制器仅对教师开放（含管理员），生命周期流转、赛程校验与榜单计算
 * 都在服务层实现，这里只做参数透传。</p>
 */
@RestController
@RequestMapping("/api/admin/contests")
@RequiredArgsConstructor
public class ContestAdminController {
    private final ContestService contestService;
    private final LeaderboardService leaderboardService;
    private final com.example.contest.leaderboard.LeaderboardProjectionCoordinator leaderboardProjection;

    @PostMapping("/{contestId}/leaderboard/rebuild")
    public ResponseEntity<Result<com.example.pojo.vo.LeaderboardRebuildVO>> rebuildLeaderboard(@PathVariable("contestId") Long contestId,
            @RequestBody @jakarta.validation.Valid com.example.pojo.dto.LeaderboardRebuildDTO request) {
        contestService.requireTeacherAccess();
        return ResponseEntity.accepted().body(Result.success(leaderboardProjection.rebuild(contestId,request)));
    }

    @GetMapping("/{contestId}/operations/{operationId}")
    public Result<com.example.pojo.vo.ContestOperationVO> operation(@PathVariable("contestId") Long contestId, @PathVariable("operationId") String operationId) {
        return Result.success(contestService.operation(contestId, operationId));
    }

    @PostMapping("/{contestId}/operations/{operationId}/resume")
    public Result<com.example.pojo.vo.ContestOperationVO> resume(@PathVariable("contestId") Long contestId, @PathVariable("operationId") String operationId) {
        return Result.success(contestService.resumeOperation(contestId, operationId));
    }

    /** 查询全部竞赛（含草稿与已取消），供管理列表使用。 */
    @GetMapping
    public Result<List<ContestAdminVO>> list() {
        return Result.success(contestService.listForManagement());
    }

    /** 查询单个竞赛的管理详情。 */
    @GetMapping("/{contestId}")
    public Result<ContestAdminVO> get(@PathVariable("contestId") Long contestId) {
        return Result.success(contestService.getForManagement(contestId));
    }

    /** 新建竞赛；协调处理中返回 202，已完成返回 201。 */
    @PostMapping
    public ResponseEntity<Result<ContestAdminVO>> create(@RequestBody SaveContestDTO request) {
        var result = contestService.create(request);
        return ResponseEntity.status(result.getOperation() != null && result.getOperation().pending() ? 202 : 201)
                .body(Result.success(result));
    }

    /** 修改竞赛；已发布竞赛仅允许修改文本、时间窗与封榜时间。 */
    @PutMapping("/{contestId}")
    public ResponseEntity<Result<ContestAdminVO>> update(
            @PathVariable("contestId") Long contestId,
            @RequestBody SaveContestDTO request
    ) {
        var result = contestService.update(contestId, request);
        return ResponseEntity.status(result.getOperation() != null && result.getOperation().pending() ? 202 : 200)
                .body(Result.success(result));
    }

    /** 发布竞赛，使其对学生可见。 */
    @PostMapping("/{contestId}/publish")
    public ResponseEntity<Result<ContestAdminVO>> publish(@PathVariable("contestId") Long contestId,
            @RequestHeader(name="Idempotency-Key",required=false) String operationId) {
        var result = operationId == null ? contestService.publish(contestId) : contestService.publish(contestId,operationId);
        return ResponseEntity.status(result.getOperation() != null && result.getOperation().pending() ? 202 : 200)
                .body(Result.success(result));
    }

    /** 取消竞赛。 */
    @PostMapping("/{contestId}/cancel")
    public ResponseEntity<Result<ContestAdminVO>> cancel(@PathVariable("contestId") Long contestId,
            @RequestHeader(name="Idempotency-Key",required=false) String operationId) {
        var result = operationId == null ? contestService.cancel(contestId) : contestService.cancel(contestId,operationId);
        return ResponseEntity.status(result.getOperation() != null && result.getOperation().pending() ? 202 : 200)
                .body(Result.success(result));
    }


    /** 管理侧分页查看竞赛榜单。 */
    @GetMapping("/{contestId}/leaderboard")
    public Result<LeaderboardVO> getLeaderboard(
            @PathVariable("contestId") Long contestId,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "50") int pageSize
    ) {
        // The class-level role annotation is deliberately absent: contest admin endpoints must
        // answer 404 (not 401/403) so anonymous and non-teacher callers cannot even confirm that
        // a management surface exists. Every other method reaches the same gate inside the service.
        contestService.requireTeacherAccess();
        return Result.success(leaderboardService.getManagedLeaderboard(contestId, page, pageSize));
    }
}
