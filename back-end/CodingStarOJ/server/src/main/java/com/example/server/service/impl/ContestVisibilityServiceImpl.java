package com.example.server.service.impl;

import com.example.common.contest.ContestFactsDirectory;
import com.example.common.contest.ContestRejudgeDirectory;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ProblemEntity;
import com.example.server.problem.LocalProblemEvaluationDirectory;
import com.example.server.service.ContestVisibilityService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/** Problem-owned adapter: no contest mapper and no callback to public contest details. */
@Service
@RequiredArgsConstructor
public class ContestVisibilityServiceImpl implements ContestVisibilityService {
    private final ContestFactsDirectory facts;
    private final LocalProblemEvaluationDirectory evaluations;
    private final ContestRejudgeDirectory rejudge;

    @Override
    public Set<Long> hiddenProblemIds(Collection<Long> problemIds) {
        if (problemIds == null || problemIds.isEmpty()) return Set.of();
        return facts.hiddenProblemIds(problemIds);
    }

    @Override
    public boolean isHiddenFromLibrary(Long problemId) {
        return problemId != null && hiddenProblemIds(List.of(problemId)).contains(problemId);
    }

    @Override
    public void requireVisibleToStudent(ProblemEntity problem) {
        if (problem == null || isHiddenFromLibrary(problem.getId())) {
            throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        }
    }

    @Override
    public void requireProblemMetadataWritable(Long problemId) {
        if (problemId != null && !facts.protectingContestIds(problemId).isEmpty()) {
            throw new BusinessException(409, "该题仍被未结束的竞赛占用，样例、时限、内存与发布状态不可修改");
        }
    }

    @Transactional
    @Override
    public void rejudgeProblemSubmissions(Long problemId) {
        if (problemId == null) return;
        List<Long> contestIds = facts.affectedContestIds(problemId);
        if (contestIds.isEmpty()) return;
        var problem = evaluations.getFactsById(problemId);
        var fixed = evaluations.capture(problem.problemKey());
        if (!problemId.equals(fixed.data().problem().problemId())) {
            throw new BusinessException(409, "REJUDGE_PROBLEM_MISMATCH");
        }
        rejudge.enqueue(problemId, fixed.evaluationVersion(), contestIds);
    }
}
