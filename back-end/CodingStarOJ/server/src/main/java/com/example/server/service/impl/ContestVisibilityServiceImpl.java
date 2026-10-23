package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.contest.ContestFactsDirectory;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.enums.EvaluationScoringPolicy;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.enums.ContestStatus;
import java.util.Objects;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.ContestVisibilityService;
import com.example.server.service.JudgeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * 竞赛可见性与冻结规则的统一实现。
 *
 * <p>题目列表、题目详情、个人状态和提交入口过去各自维护了一份略有差异的判断，
 * 这里把"题目是否被进行中的竞赛占用"收拢成唯一入口，避免规则漂移。</p>
 */
@Service
public class ContestVisibilityServiceImpl implements ContestVisibilityService {
    private static final Logger log = LoggerFactory.getLogger(ContestVisibilityServiceImpl.class);
    /** A submission may only be reset while it is not already being judged. */
    private static final List<String> TERMINAL_STATUSES = List.of(
            SubmissionStatus.FINISHED.name(),
            SubmissionStatus.FAILED.name());


    private final Clock clock;
    private final ContestFactsDirectory facts;
    private final ProblemEvaluationDirectory evaluations;
    private final ContestProblemMapper contestProblemMapper;
    private final SubmissionMapper submissionMapper;
    private final SubmissionCaseMapper submissionCaseMapper;
    private final JudgeService judgeService;
    private final ExecutorService judgeExecutor;

    public ContestVisibilityServiceImpl(
            ContestProblemMapper contestProblemMapper,
            SubmissionMapper submissionMapper,
            SubmissionCaseMapper submissionCaseMapper,
            JudgeService judgeService,
            @Qualifier("judgeExecutor") ExecutorService judgeExecutor,
            Clock clock,
            ContestFactsDirectory facts,
            ProblemEvaluationDirectory evaluations
    ) {
        this.contestProblemMapper = contestProblemMapper;
        this.submissionMapper = submissionMapper;
        this.submissionCaseMapper = submissionCaseMapper;
        this.judgeService = judgeService;
        this.judgeExecutor = judgeExecutor;
        this.clock = clock;
        this.facts = facts;
        this.evaluations = evaluations;
    }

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

        List<Long> submissionIds = new ArrayList<>();
        for (Long contestId : contestIds) {
            if (contestId == null) continue;
            resetSubmissions(contestId, problemId, submissionIds);
        }

        if (submissionIds.isEmpty()) return;
        // 判题入队必须发生在事务提交之后：否则判题线程可能读到尚未提交的旧状态与旧的逐点记录。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    enqueueAll(submissionIds);
                }
            });
        } else {
            // 单元测试或非事务调用路径下没有可注册的同步器，直接入队即可。
            enqueueAll(submissionIds);
        }
    }

    private void resetSubmissions(Long contestId, Long problemId, List<Long> submissionIds) {
        List<SubmissionEntity> submissions = submissionMapper.selectList(Wrappers.<SubmissionEntity>lambdaQuery()
                .eq(SubmissionEntity::getContestId, contestId)
                .eq(SubmissionEntity::getProblemId, problemId)
                .orderByAsc(SubmissionEntity::getCreatedAt));
        if (submissions == null) return;
        for (SubmissionEntity submission : submissions) {
            if (submission == null || submission.getId() == null) continue;
            Long submissionId = submission.getId();
            Long round = submission.getRejudgeRound() == null ? 0L : submission.getRejudgeRound();
            // Keep the existing terminal-only rejudge working for newly versioned submissions.
            // Full pending/running coordination and recovery belong to ticket 17.
            var reset = Wrappers.<SubmissionEntity>lambdaUpdate();
            if (submission.getEvaluationVersion() != null && TERMINAL_STATUSES.contains(submission.getStatus())) {
                var bound = evaluations.capture(submission.getProblemKey());
                var scoring = facts.scoringContext(contestId, problemId);
                reset.set(SubmissionEntity::getEvaluationVersion, bound.evaluationVersion())
                        .set(SubmissionEntity::getEvaluationScoringPolicy, EvaluationScoringPolicy.forContest(scoring.scoringMode()).name())
                        .set(SubmissionEntity::getEvaluationProblemScore, scoring.problemScore());
            }
            // Bump the round and reset the state in ONE conditional statement: a two-step update
            // would leave a window where the round already moved but the row still looks finished,
            // and a concurrent rejudge could then double-bump the same submission.
            int bumped = submissionMapper.update(null, reset
                    .eq(SubmissionEntity::getId, submissionId)
                    .eq(SubmissionEntity::getRejudgeRound, round)
                    .in(SubmissionEntity::getStatus, TERMINAL_STATUSES)
                    .set(SubmissionEntity::getRejudgeRound, round + 1)
                    .set(SubmissionEntity::getStatus, SubmissionStatus.QUEUED.name())
                    .set(SubmissionEntity::getVerdict, Verdict.PENDING.name())
                    .set(SubmissionEntity::getScore, null)
                    .set(SubmissionEntity::getScoreComputedAt, null)
                    .set(SubmissionEntity::getStartedAt, null)
                    .set(SubmissionEntity::getFinishedAt, null)
                    .set(SubmissionEntity::getRuntimeMessage, null)
                    .set(SubmissionEntity::getCompileOutput, null));
            if (bumped == 0) {
                // Either another path already queued this row for a newer round, or it is mid-judge.
                // Either way this round must not touch it; the owning round will write the result.
                log.warn("Rejudge skipped: submission {} is not in a terminal state on round {}",
                        submissionId, round);
                continue;
            }
            submissionCaseMapper.delete(Wrappers.<SubmissionCaseEntity>lambdaQuery()
                    .eq(SubmissionCaseEntity::getSubmissionId, submissionId));
            submissionIds.add(submissionId);
        }
    }

    private void enqueueAll(List<Long> submissionIds) {
        for (Long submissionId : submissionIds) {
            enqueueRejudge(submissionId);
        }
    }

    private void enqueueRejudge(Long submissionId) {
        try {
            judgeExecutor.execute(() -> judgeService.judge(submissionId));
        } catch (RejectedExecutionException ex) {
            failQueueAdmission(submissionId, "Judge queue is full during rejudge");
        }
    }

    private void failQueueAdmission(Long submissionId, String message) {
        submissionMapper.update(null, Wrappers.<SubmissionEntity>lambdaUpdate()
                .eq(SubmissionEntity::getId, submissionId)
                .eq(SubmissionEntity::getStatus, SubmissionStatus.QUEUED.name())
                .set(SubmissionEntity::getStatus, SubmissionStatus.FAILED.name())
                .set(SubmissionEntity::getVerdict, Verdict.SYSTEM_ERROR.name())
                .set(SubmissionEntity::getRuntimeMessage, message)
                .set(SubmissionEntity::getFinishedAt, now()));
    }
}
