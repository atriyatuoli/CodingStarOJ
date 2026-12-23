package com.example.problem.domain.change;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.domain.LocalProblemEvaluationDirectory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.CacheManager;
import com.example.problem.mapper.ProblemEvaluationChangeMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/** Applies an already persisted plan while the caller owns the problem row lock. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProblemEvaluationPlanWriter {
    private final ProblemMapper problems;
    private final TestCaseMapper cases;
    private final ProblemSolutionMapper solutions;
    private final LocalProblemEvaluationDirectory evaluations;
    private final ProblemEvaluationChangeMapper changes;
    private final Clock clock;
    private final ObjectProvider<CacheManager> caches;

    @Transactional(propagation = Propagation.MANDATORY)
    public void apply(Long problemId, long sequence, String base, String target, EvaluationChangePlan plan) {
        var problem = problems.selectById(problemId);
        if (problem == null || !evaluations.capture(problem.getProblemKey()).evaluationVersion().equals(base)) {
            throw new BusinessException(409, "EVALUATION_CHANGE_CONFLICT");
        }
        var indexes = plan.cases().stream().map(TestCaseEntity::getCaseIndex).toList();
        var removed = Wrappers.<TestCaseEntity>lambdaQuery().eq(TestCaseEntity::getProblemId, problemId);
        if (!indexes.isEmpty()) removed.notIn(TestCaseEntity::getCaseIndex, indexes);
        cases.delete(removed);
        for (var item : plan.cases()) {
            item.setProblemId(problemId);
            int changed = item.getId() == null ? cases.insert(item) : cases.updateById(item);
            if (changed != 1) throw new BusinessException(409, "EVALUATION_CHANGE_CONFLICT");
        }
        solutions.update(null, Wrappers.<ProblemSolutionEntity>lambdaUpdate()
                .eq(ProblemSolutionEntity::getProblemId, problemId).set(ProblemSolutionEntity::getActive, false));
        if (!plan.activeSolutions().isEmpty() && solutions.update(null, Wrappers.<ProblemSolutionEntity>lambdaUpdate()
                .eq(ProblemSolutionEntity::getProblemId, problemId).in(ProblemSolutionEntity::getId, plan.activeSolutions())
                .set(ProblemSolutionEntity::getActive, true).set(ProblemSolutionEntity::getUpdatedAt, now())) != plan.activeSolutions().size()) {
            throw new BusinessException(409, "EVALUATION_CHANGE_CONFLICT");
        }
        for (var promotion : plan.promotions()) {
            if (changes.promote(problemId, promotion.candidateId(), promotion.caseIndex(), now()) != 1) {
                throw new BusinessException(409, "EVALUATION_CHANGE_CONFLICT");
            }
        }
        if (changes.advanceSequence(problemId, sequence, now()) != 1
                || !evaluations.capture(problem.getProblemKey()).evaluationVersion().equals(target)) {
            throw new BusinessException(409, "EVALUATION_CHANGE_CONFLICT");
        }
    }

    public void invalidateCaches() {
        caches.ifAvailable(manager -> {
            for (String name : List.of("problemDetail", "problemAdmin", "problemList")) {
                var cache = manager.getCache(name);
                if (cache != null) cache.clear();
            }
        });
    }

    public void invalidateAfterCommit() {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try { invalidateCaches(); }
                catch (RuntimeException failure) { log.warn("Problem cache invalidation deferred: {}", failure.getClass().getSimpleName()); }
            }
        });
    }

    private LocalDateTime now() { return LocalDateTime.now(clock); }
}
