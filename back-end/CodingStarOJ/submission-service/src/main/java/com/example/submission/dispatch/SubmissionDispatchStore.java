package com.example.submission.dispatch;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.dto.CreateSubmissionDTO;
import com.example.pojo.entity.JudgeTaskEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.JudgeTaskState;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.CreateSubmissionVO;
import com.example.submission.mapper.JudgeTaskMapper;
import com.example.submission.mapper.SubmissionMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.UUID;

@Service
public class SubmissionDispatchStore {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SubmissionDispatchStore.class);
    private final SubmissionMapper submissions;
    private final JudgeTaskMapper tasks;
    private final JudgeProperties judge;
    private final JudgeDispatchProperties properties;
    private final TransactionTemplate transactions;
    private final com.example.submission.service.SubmissionEvaluationChanges evaluationChanges;
    private final com.example.submission.leaderboard.LeaderboardEventStore leaderboard;

    public SubmissionDispatchStore(SubmissionMapper submissions, JudgeTaskMapper tasks, JudgeProperties judge,
                                   JudgeDispatchProperties properties, TransactionTemplate transactions,
                                   com.example.submission.service.SubmissionEvaluationChanges evaluationChanges,
                                   com.example.submission.leaderboard.LeaderboardEventStore leaderboard) {
        this.submissions = submissions;
        this.tasks = tasks;
        this.judge = judge;
        this.properties = properties;
        this.evaluationChanges=evaluationChanges;
        this.leaderboard=leaderboard;
        this.transactions = new TransactionTemplate(Objects.requireNonNull(transactions.getTransactionManager()));
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public CreateSubmissionVO replay(Long userId, CreateSubmissionDTO request) {
        if (request.getIdempotencyKey() == null) return null;
        SubmissionEntity previous = submissions.selectOne(Wrappers.<SubmissionEntity>lambdaQuery()
                .eq(SubmissionEntity::getUserId, userId).eq(SubmissionEntity::getIdempotencyKey, request.getIdempotencyKey()));
        if (previous == null) return null;
        if (!Objects.equals(previous.getProblemKey(), request.getProblemId())
                || !Objects.equals(previous.getLanguage(), request.getLanguage().name())
                || !Objects.equals(previous.getSourceCode(), request.getSourceCode())
                || !Objects.equals(previous.getContestId(), request.getContestId())) {
            throw new BusinessException(409, "IDEMPOTENCY_KEY_CONFLICT: 请求标识已用于不同内容");
        }
        return accepted(previous);
    }

    public CreateSubmissionVO accept(SubmissionEntity submission, CreateSubmissionDTO request) {
        return transactions.execute(status -> {
            tasks.lockAdmission();
            CreateSubmissionVO replay = replay(submission.getUserId(), request);
            if (replay != null) return replay;
            requireCapacity(submission.getUserId());
            evaluationChanges.bindAdmission(submission);
            submission.setIdempotencyKey(request.getIdempotencyKey());
            if (submissions.insert(submission) != 1) throw new IllegalStateException("Submission was not saved");
            if ("WAITING_REJUDGE".equals(submission.getStatus())) evaluationChanges.recordAdmission(submission);
            else insertTask(submission.getId(), 0L);
            leaderboard.append(submission.getId());
            log.info("submission.admission.staged requestId={} submission={} round={}", com.example.common.http.ServiceHeaders.currentRequestId(),
                    submission.getId(), submission.getRejudgeRound());
            return accepted(submission);
        });
    }

    void requireCapacity(Long userId) {
        if (tasks.activeSubmissions(null, properties.getMaxPending()).size() >= properties.getMaxPending()) {
            throw new BusinessException(503, "SUBMISSION_CAPACITY_EXCEEDED: 待判容量已满，本次提交未受理");
        }
        int perUser = Math.max(1, judge.getMaxPendingSubmissionsPerUser());
        if (userId != null && tasks.activeSubmissions(userId, perUser).size() >= perUser) {
            throw new BusinessException(429, "Too many pending submissions; 本次提交未受理");
        }
    }

    /** Joins the existing rejudge transaction: reset and durable dispatch commit together. */
    public int lockRejudgeCapacity() {
        tasks.lockAdmission();
        return Math.max(0,properties.getMaxPending()-tasks.activeSubmissions(null,properties.getMaxPending()).size());
    }

    /** Joins the existing rejudge transaction: reset and durable dispatch commit together. */
    public void enqueueRejudge(Long submissionId, long round) {
        transactions.executeWithoutResult(status -> {
            tasks.lockAdmission();
            // The caller has already reset this row, so it occupies one slot in this count.
            if (tasks.activeSubmissions(null, properties.getMaxPending() + 1).size() > properties.getMaxPending()) {
                throw new BusinessException(503, "SUBMISSION_CAPACITY_EXCEEDED: 重测待判容量已满");
            }
            insertTask(submissionId, round);
            leaderboard.append(submissionId);
        });
    }

    private void insertTask(Long submissionId, long round) {
        if (tasks.insertPending(UUID.randomUUID().toString(), submissionId, round) != 1) {
            throw new IllegalStateException("Dispatch record was not saved");
        }
    }

    /** Returns only after the READY task and public QUEUED progress have committed. */
    public void receive(JudgeDispatchMessage message) {
        transactions.executeWithoutResult(status -> {
            JudgeTaskEntity task = tasks.selectOne(Wrappers.<JudgeTaskEntity>lambdaQuery()
                    .eq(JudgeTaskEntity::getId, message.taskId()).last("FOR UPDATE"));
            if (task == null || !task.getSubmissionId().equals(message.submissionId())
                    || !task.getEvaluationRound().equals(message.evaluationRound())) {
                throw new IllegalArgumentException("Unknown dispatch identity");
            }
            if (task.getState() != JudgeTaskState.WAITING_DISPATCH) return;
            int queued = submissions.update(null, Wrappers.<SubmissionEntity>lambdaUpdate()
                    .eq(SubmissionEntity::getId, message.submissionId())
                    .eq(SubmissionEntity::getRejudgeRound, message.evaluationRound())
                    .in(SubmissionEntity::getStatus, SubmissionStatus.WAITING_DISPATCH.name(), SubmissionStatus.QUEUED.name())
                    .set(SubmissionEntity::getStatus, SubmissionStatus.QUEUED.name()));
            tasks.update(null, Wrappers.<JudgeTaskEntity>lambdaUpdate().eq(JudgeTaskEntity::getId, task.getId())
                    .set(JudgeTaskEntity::getState, queued == 0 ? JudgeTaskState.DONE : JudgeTaskState.READY)
                    .setSql("received_at = CURRENT_TIMESTAMP(6), updated_at = CURRENT_TIMESTAMP(6)")
                    .set(JudgeTaskEntity::getDispatchOwner, null).set(JudgeTaskEntity::getDispatchLeaseUntil, null));
        });
    }

    private static CreateSubmissionVO accepted(SubmissionEntity row) {
        return new CreateSubmissionVO(row.getId(), SubmissionStatus.valueOf(row.getStatus()),
                Verdict.valueOf(row.getVerdict()), row.getCreatedAt());
    }
}
