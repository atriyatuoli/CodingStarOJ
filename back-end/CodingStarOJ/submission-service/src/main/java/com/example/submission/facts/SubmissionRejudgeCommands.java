package com.example.submission.facts;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.submission.dispatch.JudgeDispatchProperties;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.enums.EvaluationScoringPolicy;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import com.example.submission.dispatch.SubmissionDispatchStore;
import com.example.submission.mapper.SubmissionMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Existing local command, kept within the submission owner until coordinated rejudge (ticket 17). */
@Service
@RequiredArgsConstructor
public class SubmissionRejudgeCommands {
    private static final Logger log = LoggerFactory.getLogger(SubmissionRejudgeCommands.class);
    private static final List<String> TERMINAL_STATUSES = List.of(SubmissionStatus.FINISHED.name(), SubmissionStatus.FAILED.name());
    private final SubmissionMapper submissionMapper;
    private final SubmissionCaseMapper submissionCaseMapper;
    private final SubmissionDispatchStore dispatch;
    private final JudgeDispatchProperties properties;

    @Transactional
    public long resetTerminalBatch(RejudgeTerminalCommand command,long cursor,long upper) {
        int available=dispatch.lockRejudgeCapacity();
        List<SubmissionEntity> submissions = submissionMapper.selectList(Wrappers.<SubmissionEntity>lambdaQuery()
                .select(SubmissionEntity::getId,SubmissionEntity::getRejudgeRound,SubmissionEntity::getStatus,
                        SubmissionEntity::getEvaluationVersion,SubmissionEntity::getEvaluationScoringPolicy,SubmissionEntity::getEvaluationProblemScore)
                .eq(SubmissionEntity::getContestId, command.contestId())
                .eq(SubmissionEntity::getProblemId, command.problemId())
                .gt(SubmissionEntity::getId,cursor).le(SubmissionEntity::getId,upper)
                .orderByAsc(SubmissionEntity::getId).last("LIMIT "+properties.getBatchSize()));
        if (submissions==null) throw new BusinessException(503,"REJUDGE_DATA_UNAVAILABLE");
        if (submissions.isEmpty()) return upper;
        boolean blocked=false;
        for (SubmissionEntity submission : submissions) {
            if (submission == null || submission.getId() == null) throw new BusinessException(503,"REJUDGE_DATA_UNAVAILABLE");
            Long submissionId = submission.getId();
            boolean current=command.evaluationVersion().equals(submission.getEvaluationVersion())
                    && EvaluationScoringPolicy.forContest(command.scoringMode()).name().equals(submission.getEvaluationScoringPolicy())
                    && java.util.Objects.equals(command.problemScore(),submission.getEvaluationProblemScore());
            if (!TERMINAL_STATUSES.contains(submission.getStatus()) || current) { cursor=submissionId; continue; }
            if (available==0) { blocked=true; break; }
            Long round = submission.getRejudgeRound() == null ? 0L : submission.getRejudgeRound();
            // Keep the existing terminal-only rejudge working for newly versioned submissions.
            // Full pending/running coordination and recovery belong to ticket 17.
            var reset = Wrappers.<SubmissionEntity>lambdaUpdate();
            reset.set(SubmissionEntity::getEvaluationVersion,command.evaluationVersion())
                    .set(SubmissionEntity::getEvaluationScoringPolicy,EvaluationScoringPolicy.forContest(command.scoringMode()).name())
                    .set(SubmissionEntity::getEvaluationProblemScore,command.problemScore());
            // Bump the round and reset the state in ONE conditional statement: a two-step update
            // would leave a window where the round already moved but the row still looks finished,
            // and a concurrent rejudge could then double-bump the same submission.
            int bumped = submissionMapper.update(null, reset
                    .eq(SubmissionEntity::getId, submissionId)
                    .eq(SubmissionEntity::getRejudgeRound, round)
                    .in(SubmissionEntity::getStatus, TERMINAL_STATUSES)
                    .set(SubmissionEntity::getRejudgeRound, round + 1)
                    .set(SubmissionEntity::getStatus, SubmissionStatus.WAITING_DISPATCH.name())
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
                cursor=submissionId;
                continue;
            }
            submissionCaseMapper.delete(Wrappers.<SubmissionCaseEntity>lambdaQuery()
                    .eq(SubmissionCaseEntity::getSubmissionId, submissionId));
            dispatch.enqueueRejudge(submissionId, round + 1);
            available--;
            cursor=submissionId;
        }
        return !blocked && submissions.size()<properties.getBatchSize() ? upper : cursor;
    }

}
