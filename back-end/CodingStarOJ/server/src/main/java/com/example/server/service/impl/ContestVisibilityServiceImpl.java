package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.contest.ContestFactsDirectory;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.enums.ContestStatus;
import java.util.Objects;
import com.example.pojo.entity.ProblemEntity;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.service.ContestVisibilityService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 竞赛可见性与冻结规则的统一实现。
 *
 * <p>题目列表、题目详情、个人状态和提交入口过去各自维护了一份略有差异的判断，
 * 这里把"题目是否被进行中的竞赛占用"收拢成唯一入口，避免规则漂移。</p>
 */
@Service
@lombok.RequiredArgsConstructor
public class ContestVisibilityServiceImpl implements ContestVisibilityService {
    private final ContestProblemMapper contestProblemMapper;
    private final com.example.server.submission.SubmissionRejudgeCommands rejudge;
    private final Clock clock;
    private final ContestFactsDirectory facts;

    /** One instant per request: every window decision inside a call reuses this now. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    @Override
    public Set<Long> hiddenProblemIds(Collection<Long> problemIds) {
        if (problemIds == null || problemIds.isEmpty()) return Set.of();
        return facts.hiddenProblemIds(problemIds);
    }

    @Override
    public boolean isHiddenFromLibrary(Long problemId) {
        if (problemId == null) return false;
        return hiddenProblemIds(List.of(problemId)).contains(problemId);
    }

    @Override
    public boolean problemsHiddenInDetail(ContestEntity contest, boolean teacher, boolean registered,
                                          LocalDateTime now) {
        if (teacher) return false;
        if (contest == null) return true;
        LocalDateTime effectiveNow = now == null ? now() : now;
        ContestStatus status = ContestStatus.from(contest.getStatus());
        // Branch (1) fails closed: DRAFT, CANCELLED, or before the start (a missing start_at counts
        // as "before start").
        if (status == ContestStatus.DRAFT || status == ContestStatus.CANCELLED
                || contest.getStartAt() == null || effectiveNow.isBefore(contest.getStartAt())) {
            return true;
        }
        // Branch (2): inside the window only registered callers see the problem set. This is
        // independent of problems_public, so the switch can never open the set early.
        if (contest.getEndAt() == null) {
            // Fail closed: without an end timestamp the phase cannot be derived, so the set stays
            // hidden even from registered callers.
            return true;
        }
        if (effectiveNow.isBefore(contest.getEndAt())) {
            return !registered;
        }
        // Branch (3): after the end the outcome follows public-library visibility. Registered
        // participants keep review access; anonymous viewers need this contest to have released
        // its problems and no other referencing contest to still hide them.
        if (registered) return false;
        if (!Boolean.TRUE.equals(contest.getProblemsPublic())) return true;
        return anyProblemStillHidden(contest.getId());
    }

    /** True when at least one problem of the contest is still hidden by any referencing contest. */
    private boolean anyProblemStillHidden(Long contestId) {
        if (contestId == null) return false;
        List<Long> problemIds = contestProblemMapper.selectList(
                        Wrappers.<ContestProblemEntity>lambdaQuery()
                                .eq(ContestProblemEntity::getContestId, contestId))
                .stream()
                .map(ContestProblemEntity::getProblemId)
                .filter(Objects::nonNull)
                .toList();
        if (problemIds.isEmpty()) return false;
        Set<Long> hidden = hiddenProblemIds(problemIds);
        return hidden != null && !hidden.isEmpty();
    }

    @Override
    public void requireVisibleToStudent(ProblemEntity problem) {
        if (problem == null) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
        // 返回 404 而不是 403：被竞赛隐藏的题目不能向学生确认“题目存在但不可见”。
        if (isHiddenFromLibrary(problem.getId())) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
    }

    @Override
    public void requireProblemMetadataWritable(Long problemId) {
        if (problemId == null) return;
        if (!facts.protectingContestIds(problemId).isEmpty()) {
            throw new BusinessException(409, "该题仍被未结束的竞赛占用，样例、时限、内存与发布状态不可修改");
        }
    }

    @Transactional
    @Override
    public void rejudgeProblemSubmissions(Long problemId) {
        if (problemId == null) return;
        List<Long> contestIds = facts.affectedContestIds(problemId);
        if (contestIds.isEmpty()) return;

        for (Long contestId : contestIds) {
            if (contestId == null) continue;
            rejudge.resetTerminalSubmissions(contestId, problemId);
        }

    }

}
