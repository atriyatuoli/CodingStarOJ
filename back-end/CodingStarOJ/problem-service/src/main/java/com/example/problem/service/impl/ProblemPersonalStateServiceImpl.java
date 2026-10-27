package com.example.problem.service.impl;

import com.example.common.web.auth.CurrentUserAccess;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemFavoriteEntity;
import com.example.common.submission.SubmissionFactsDirectory;
import com.example.pojo.vo.ProblemPersonalStatusVO;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.problem.mapper.ProblemFavoriteMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemPersonalStateService;
import com.example.problem.service.ProblemService;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ProblemPersonalStateServiceImpl implements ProblemPersonalStateService {
    private final ProblemFavoriteMapper favoriteMapper;
    private final SubmissionFactsDirectory submissions;
    private final ProblemService problemService;
    private final CurrentUserAccess userService;
    private final ContestVisibilityService contestVisibilityService;

    @Override
    public ProblemPersonalStatusVO status(Long problemId) {
        CurrentUser user = userService.requireCurrentUser();
        return batchStatusForUser(List.of(problemId), user.userId()).getOrDefault(problemId, available(false, false));
    }

    @Override
    public ProblemPersonalStatusVO statusIfAuthenticated(String problemKey) {
        CurrentUser user = AuthContext.current();
        if (user == null) return unavailable();
        ProblemEntity problem = user.isTeacher()
                ? problemService.getProblemEntityIncludingArchived(problemKey)
                : requireVisibleProblem(problemKey);
        return batchStatusForUser(List.of(problem.getId()), user.userId()).get(problem.getId());
    }

    @Override
    public ProblemPersonalStatusVO statusForContest(String problemKey) {
        CurrentUser user = userService.requireCurrentUser();
        ProblemEntity problem = user.isTeacher()
                ? problemService.getProblemEntityIncludingArchived(problemKey)
                : requireAvailableProblem(problemKey);
        return batchStatusForUser(List.of(problem.getId()), user.userId()).get(problem.getId());
    }

    @Override
    public ProblemPersonalStatusVO statusForViewer(Long problemId, Long userId) {
        if (problemId == null || problemId <= 0 || userId == null || userId <= 0) {
            throw new BusinessException(400, "INVALID_PROBLEM_VIEWER");
        }
        return batchStatusForUser(List.of(problemId), userId).get(problemId);
    }

    @Override
    public Map<Long, ProblemPersonalStatusVO> batchStatus(List<Long> problemIds) {
        CurrentUser user = AuthContext.current();
        if (user == null || problemIds == null || problemIds.isEmpty()) {
            Map<Long, ProblemPersonalStatusVO> unavailable = new HashMap<>();
            if (problemIds != null) for (Long id : problemIds) unavailable.put(id, unavailable());
            return unavailable;
        }
        return batchStatusForUser(problemIds, user.userId());
    }

    @Override
    public ProblemPersonalStatusVO favorite(String problemKey) {
        CurrentUser user = userService.requireCurrentUser();
        ProblemEntity problem = requireVisibleProblem(problemKey);
        ProblemFavoriteEntity entity = new ProblemFavoriteEntity();
        entity.setUserId(user.userId());
        entity.setProblemId(problem.getId());
        entity.setCreatedAt(LocalDateTime.now());
        try {
            favoriteMapper.insert(entity);
        } catch (DuplicateKeyException ignored) {
            // PUT is intentionally idempotent.
        }
        return available(true, solvedFor(user.userId(), problem.getId()));
    }

    @Override
    public ProblemPersonalStatusVO unfavorite(String problemKey) {
        CurrentUser user = userService.requireCurrentUser();
        ProblemEntity problem = requireVisibleProblem(problemKey);
        favoriteMapper.delete(Wrappers.<ProblemFavoriteEntity>lambdaQuery()
                .eq(ProblemFavoriteEntity::getUserId, user.userId())
                .eq(ProblemFavoriteEntity::getProblemId, problem.getId()));
        return available(false, solvedFor(user.userId(), problem.getId()));
    }

    @Override
    public void requireAuthenticatedForFilter() {
        userService.requireCurrentUser();
    }

    private Map<Long, ProblemPersonalStatusVO> batchStatusForUser(List<Long> problemIds, Long userId) {
        Set<Long> ids = new HashSet<>(problemIds);
        Set<Long> favorites = favoriteMapper.selectObjs(Wrappers.<ProblemFavoriteEntity>lambdaQuery()
                        .select(ProblemFavoriteEntity::getProblemId)
                        .eq(ProblemFavoriteEntity::getUserId, userId)
                        .in(ProblemFavoriteEntity::getProblemId, ids))
                .stream()
                .map(value -> ((Number) value).longValue())
                .collect(Collectors.toSet());
        Set<Long> solved = submissions.solvedProblemIds(userId, ids);
        Map<Long, ProblemPersonalStatusVO> result = new HashMap<>();
        for (Long id : ids) result.put(id, available(favorites.contains(id), solved.contains(id)));
        return result;
    }

    private boolean solvedFor(Long userId, Long problemId) {
        return submissions.solvedProblemIds(userId, List.of(problemId)).contains(problemId);
    }

    private ProblemEntity requireVisibleProblem(String problemKey) {
        ProblemEntity problem = requireAvailableProblem(problemKey);
        contestVisibilityService.requireVisibleToStudent(problem);
        return problem;
    }

    private ProblemEntity requireAvailableProblem(String problemKey) {
        ProblemEntity problem = problemService.getProblemEntity(problemKey);
        if (Boolean.TRUE.equals(problem.getArchived())
                || "DRAFT".equalsIgnoreCase(problem.getPublicationStatus())
                || !problemService.hasActiveReferenceSolution(problem.getId())) {
            throw new BusinessException(404, "Problem not found: " + problemKey);
        }
        return problem;
    }

    private ProblemPersonalStatusVO available(boolean favorite, boolean solved) {
        ProblemPersonalStatusVO result = new ProblemPersonalStatusVO();
        result.setPersonalStateAvailable(true);
        result.setFavorite(favorite);
        result.setSolved(solved);
        return result;
    }

    private ProblemPersonalStatusVO unavailable() {
        ProblemPersonalStatusVO result = new ProblemPersonalStatusVO();
        result.setPersonalStateAvailable(false);
        result.setFavorite(false);
        result.setSolved(false);
        return result;
    }
}

