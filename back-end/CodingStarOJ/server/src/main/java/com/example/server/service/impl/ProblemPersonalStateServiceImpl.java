package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemFavoriteEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.ProblemPersonalStatusVO;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.server.mapper.ProblemFavoriteMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.ContestVisibilityService;
import com.example.server.service.ProblemPersonalStateService;
import com.example.server.service.ProblemService;
import com.example.server.service.UserService;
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
    private final SubmissionMapper submissionMapper;
    private final ProblemService problemService;
    private final UserService userService;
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
        Set<Long> solved = submissionMapper.selectObjs(Wrappers.<SubmissionEntity>lambdaQuery()
                        .select(SubmissionEntity::getProblemId)
                        .eq(SubmissionEntity::getUserId, userId)
                        .in(SubmissionEntity::getProblemId, ids)
                        .eq(SubmissionEntity::getStatus, SubmissionStatus.FINISHED.name())
                        .eq(SubmissionEntity::getVerdict, Verdict.ACCEPTED.name()))
                .stream()
                .map(value -> ((Number) value).longValue())
                .collect(Collectors.toSet());
        Map<Long, ProblemPersonalStatusVO> result = new HashMap<>();
        for (Long id : ids) result.put(id, available(favorites.contains(id), solved.contains(id)));
        return result;
    }

    private boolean solvedFor(Long userId, Long problemId) {
        return submissionMapper.selectCount(Wrappers.<SubmissionEntity>lambdaQuery()
                .eq(SubmissionEntity::getUserId, userId)
                .eq(SubmissionEntity::getProblemId, problemId)
                .eq(SubmissionEntity::getStatus, SubmissionStatus.FINISHED.name())
                .eq(SubmissionEntity::getVerdict, Verdict.ACCEPTED.name())) > 0;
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

