package com.example.submission.dispatch;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.RetrySubmissionDTO;
import com.example.pojo.vo.SubmissionExecutionVO;
import com.example.pojo.entity.JudgeTaskEntity;
import com.example.pojo.entity.SubmissionCaseEntity;
import com.example.pojo.enums.JudgeExecutionEvent;
import com.example.pojo.enums.JudgeExecutionFailure;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.JudgeTaskState;
import com.example.pojo.enums.SubmissionStatus;
import com.example.submission.mapper.JudgeTaskMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** All execution writes serialize on the task and current submission, before checking DB time. */
@Service
public class JudgeExecutionStore {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(JudgeExecutionStore.class);
    private final JudgeTaskMapper tasks;
    private final SubmissionMapper submissions;
    private final SubmissionCaseMapper cases;
    private final JudgeExecutionProperties properties;
    private final TransactionTemplate transactions;
    private final SubmissionDispatchStore admission;
    private final com.example.submission.leaderboard.LeaderboardEventStore leaderboard;

    public JudgeExecutionStore(JudgeTaskMapper tasks, SubmissionMapper submissions, SubmissionCaseMapper cases,
                               JudgeExecutionProperties properties, TransactionTemplate transactions, SubmissionDispatchStore admission,
                               com.example.submission.leaderboard.LeaderboardEventStore leaderboard) {
        this.tasks = tasks;
        this.submissions = submissions;
        this.cases = cases;
        this.properties = properties;
        this.admission = admission;
        this.leaderboard = leaderboard;
        this.transactions = new TransactionTemplate(Objects.requireNonNull(transactions.getTransactionManager()));
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public List<JudgeTaskEntity> ready(int limit) { return tasks.readyExecution(tasks.databaseNow(), limit); }

    public SubmissionExecutionVO view(Long submissionId, long round, boolean teacher) {
        var task = tasks.selectOne(Wrappers.<JudgeTaskEntity>lambdaQuery().eq(JudgeTaskEntity::getSubmissionId, submissionId)
                .eq(JudgeTaskEntity::getEvaluationRound, round));
        if (task == null) return null;
        var history = teacher ? tasks.executionHistory(task.getId()).stream().map(item ->
                new SubmissionExecutionVO.Audit(item.getAttempt(), item.getEventType(), item.getReason(), item.getActorId(), item.getCreatedAt())).toList()
                : List.<SubmissionExecutionVO.Audit>of();
        Long retryAfterMs = task.getState() == JudgeTaskState.RETRY_WAIT
                ? Math.max(0, Duration.between(tasks.databaseNow(), task.getNextExecutionAt()).toMillis()) : null;
        return new SubmissionExecutionVO(task.getState(), round, task.getFencingToken(), task.getExecutionAttempts(),
                task.getCycleAttempts(), task.getMaxAttempts()==0 ? properties.getMaxRetries()+1 : task.getMaxAttempts(),
                task.getState()==JudgeTaskState.RETRY_WAIT ? task.getNextExecutionAt() : null,
                retryAfterMs, task.getLastExecutionError(), teacher && task.getState()==JudgeTaskState.EXHAUSTED, history);
    }

    /** Explicit teacher command: same request replays, different/stale requests never reset a running budget. */
    public void retry(Long submissionId, Long actorId, RetrySubmissionDTO request) {
        transactions.executeWithoutResult(transaction -> {
            tasks.lockAdmission();
            var snapshot = submissions.selectById(submissionId);
            if (snapshot == null) throw new BusinessException(404,"Submission not found");
            if (!Objects.equals(snapshot.getRejudgeRound(), request.expectedRound())) throw new BusinessException(409,"EXECUTION_RETRY_STALE");
            var task = tasks.selectOne(Wrappers.<JudgeTaskEntity>lambdaQuery().eq(JudgeTaskEntity::getSubmissionId, submissionId)
                    .eq(JudgeTaskEntity::getEvaluationRound, snapshot.getRejudgeRound()).last("FOR UPDATE"));
            if (task == null) throw new BusinessException(409,"EXECUTION_RETRY_UNAVAILABLE");
            var submission = lockSubmission(submissionId);
            if (!Objects.equals(submission.getRejudgeRound(), request.expectedRound())) throw new BusinessException(409,"EXECUTION_RETRY_STALE");
            var previous = tasks.retryRequest(task.getId(), request.requestId().toString());
            if (previous != null) {
                if (!Objects.equals(previous.getActorId(),actorId) || !Objects.equals(previous.getAttempt(),request.expectedAttempt())
                        || !Objects.equals(previous.getReason(),request.reason().trim())) throw new BusinessException(409,"IDEMPOTENCY_KEY_CONFLICT");
                return;
            }
            if (task.getState()!=JudgeTaskState.EXHAUSTED || !Objects.equals(task.getFencingToken(),request.expectedAttempt())
                    || !SubmissionStatus.FAILED.name().equals(submission.getStatus()) || !"SYSTEM_ERROR".equals(submission.getVerdict())) {
                throw new BusinessException(409,"EXECUTION_RETRY_STALE: Only exhausted current execution can be retried");
            }
            admission.requireCapacity(submission.getUserId());
            var now = tasks.databaseNow();
            task.setCycleAttempts(0);
            task.setMaxAttempts(properties.getMaxRetries()+1);
            task.setAttemptStarted(false);
            task.setNextExecutionAt(now);
            tasks.updateById(task);
            release(task, JudgeTaskState.READY, now);
            if (tasks.executionAudit(task, JudgeExecutionEvent.TEACHER_RETRY.name(),actorId,request.requestId().toString(),request.reason().trim(),now)!=1) {
                throw new IllegalStateException("Teacher retry audit was not saved");
            }
            submissions.update(null,Wrappers.<SubmissionEntity>lambdaUpdate().eq(SubmissionEntity::getId,submissionId)
                    .eq(SubmissionEntity::getRejudgeRound,task.getEvaluationRound())
                    .set(SubmissionEntity::getStatus,"QUEUED").set(SubmissionEntity::getVerdict,"PENDING")
                    .set(SubmissionEntity::getCompileOutput,null).set(SubmissionEntity::getRuntimeMessage,"Teacher execution retry accepted")
                    .set(SubmissionEntity::getStartedAt,null).set(SubmissionEntity::getFinishedAt,null)
                    .set(SubmissionEntity::getScore,null).set(SubmissionEntity::getScoreComputedAt,null));
            cases.delete(Wrappers.<SubmissionCaseEntity>lambdaQuery()
                    .eq(SubmissionCaseEntity::getSubmissionId,submissionId));
            leaderboard.append(submissionId);
        });
    }

    public JudgeAttempt claim(String taskId, String owner) {
        return transactions.execute(transaction -> {
            var task = lockTask(taskId);
            if (task == null || (task.getState() != JudgeTaskState.READY && task.getState() != JudgeTaskState.RETRY_WAIT)) return null;
            var submission = lockSubmission(task.getSubmissionId());
            var now = tasks.databaseNow();
            if (!current(task, submission)) { supersede(task, now); return null; }
            if (task.getNextExecutionAt().isAfter(now)) return null;
            task.setState(JudgeTaskState.RUNNING);
            task.setLeaseOwner(owner);
            task.setLeaseUntil(now.plusNanos(properties.getLeaseMs() * 1000000));
            task.setFencingToken(task.getFencingToken() + 1);
            task.setAttemptStarted(false);
            task.setUpdatedAt(now);
            tasks.updateById(task);
            audit(task, JudgeExecutionEvent.CLAIMED, null, now);
            // Initial next_execution_at defaults to task creation, before broker delivery.
            var readyAt = task.getNextExecutionAt();
            if (task.getReceivedAt() != null && task.getReceivedAt().isAfter(readyAt)) {
                readyAt = task.getReceivedAt();
            }
            log.info("judge.queue task={} submission={} round={} attempt={} readyWaitMs={}",
                    taskId, task.getSubmissionId(), task.getEvaluationRound(), task.getFencingToken(),
                    Duration.between(readyAt, now).toMillis());
            submissions.update(null, Wrappers.<SubmissionEntity>lambdaUpdate().eq(SubmissionEntity::getId, submission.getId())
                    .eq(SubmissionEntity::getRejudgeRound, task.getEvaluationRound()).set(SubmissionEntity::getStatus, "QUEUED"));
            return new JudgeAttempt(task.getId(), task.getSubmissionId(), task.getEvaluationRound(), owner, task.getFencingToken());
        });
    }

    public boolean start(JudgeAttempt attempt) {
        return owned(attempt, (task, submission, now) -> {
            if (Boolean.TRUE.equals(task.getAttemptStarted())) return false;
            task.setAttemptStarted(true);
            task.setExecutionAttempts(task.getExecutionAttempts() + 1);
            task.setCycleAttempts(task.getCycleAttempts() + 1);
            if (task.getMaxAttempts()==0) task.setMaxAttempts(properties.getMaxRetries()+1);
            tasks.updateById(task);
            audit(task, JudgeExecutionEvent.EXECUTION_STARTED, null, now);
            return true;
        });
    }

    public void releaseRejected(JudgeAttempt attempt) {
        owned(attempt, (task, submission, now) -> {
            if (Boolean.TRUE.equals(task.getAttemptStarted())) return false;
            release(task, JudgeTaskState.READY, now);
            audit(task, JudgeExecutionEvent.EXECUTOR_REJECTED, null, now);
            return true;
        });
    }

    public boolean renew(JudgeAttempt attempt) {
        return owned(attempt, (task, submission, now) -> {
            task.setLeaseUntil(now.plusNanos(properties.getLeaseMs() * 1000000));
            task.setUpdatedAt(now);
            tasks.updateById(task);
            return true;
        });
    }

    public boolean isOwned(JudgeAttempt attempt) { return owned(attempt, (task, submission, now) -> true); }

    public boolean progress(JudgeAttempt attempt, BooleanSupplier write) {
        return owned(attempt, (task, submission, now) -> write.getAsBoolean());
    }

    /** The callback writes the result and every case; DONE, audit and outbox share that transaction. */
    public boolean finish(JudgeAttempt attempt, BooleanSupplier write) {
        return owned(attempt, (task, submission, now) -> {
            if (!Boolean.TRUE.equals(task.getAttemptStarted())) return false;
            if (!write.getAsBoolean()) throw new IllegalStateException("Current result write missed");
            task.setLastExecutionError(null);
            release(task, JudgeTaskState.DONE, now);
            audit(task, JudgeExecutionEvent.COMPLETED, null, now);
            emit(task, submissions.selectById(submission.getId()), now);
            return true;
        });
    }

    public void failed(JudgeAttempt attempt, JudgeExecutionFailure code) {
        owned(attempt, (task, submission, now) -> {
            retryOrExhaust(task, submission, code, now);
            return true;
        });
    }

    public void recoverExpired(int limit) {
        for (var candidate : tasks.expiredExecution(tasks.databaseNow(), limit)) {
            transactions.executeWithoutResult(transaction -> {
                var task = lockTask(candidate.getId());
                if (task == null || task.getState() != JudgeTaskState.RUNNING) return;
                var submission = lockSubmission(task.getSubmissionId());
                var now = tasks.databaseNow();
                if (!current(task, submission)) { supersede(task, now); return; }
                if (task.getLeaseUntil() != null && task.getLeaseUntil().isAfter(now)) return;
                if (!Boolean.TRUE.equals(task.getAttemptStarted())) {
                    release(task, JudgeTaskState.READY, now);
                    audit(task, JudgeExecutionEvent.EXPIRED_BEFORE_START, JudgeExecutionFailure.LEASE_EXPIRED.name(), now);
                } else {
                    retryOrExhaust(task, submission, JudgeExecutionFailure.LEASE_EXPIRED, now);
                }
            });
        }
    }

    private void retryOrExhaust(JudgeTaskEntity task, SubmissionEntity submission, JudgeExecutionFailure code, LocalDateTime now) {
        task.setLastExecutionError(code.name());
        if (task.getMaxAttempts()==0) task.setMaxAttempts(properties.getMaxRetries()+1);
        boolean exhausted = task.getCycleAttempts() >= task.getMaxAttempts();
        task.setNextExecutionAt(exhausted ? now : now.plusNanos(properties.backoff(task.getCycleAttempts()) * 1000000));
        release(task, exhausted ? JudgeTaskState.EXHAUSTED : JudgeTaskState.RETRY_WAIT, now);
        var update = Wrappers.<SubmissionEntity>lambdaUpdate().eq(SubmissionEntity::getId, submission.getId())
                .eq(SubmissionEntity::getRejudgeRound, task.getEvaluationRound())
                .set(SubmissionEntity::getStatus, exhausted ? SubmissionStatus.FAILED.name() : SubmissionStatus.RETRY_PENDING.name())
                .set(SubmissionEntity::getVerdict, exhausted ? "SYSTEM_ERROR" : "PENDING")
                .set(SubmissionEntity::getRuntimeMessage, exhausted ? "EXECUTION_RETRIES_EXHAUSTED: " + code : "Execution retry pending: " + code)
                .set(SubmissionEntity::getCompileOutput, null).set(SubmissionEntity::getStartedAt, null)
                .set(SubmissionEntity::getFinishedAt, exhausted ? now : null)
                .set(SubmissionEntity::getScore, exhausted && submission.getContestId() != null ? 0 : null)
                .set(SubmissionEntity::getScoreComputedAt, exhausted && submission.getContestId() != null ? now : null);
        if (submissions.update(update) != 1) throw new IllegalStateException("Current retry write missed");
        cases.delete(Wrappers.<SubmissionCaseEntity>lambdaQuery()
                .eq(SubmissionCaseEntity::getSubmissionId, submission.getId()));
        audit(task, exhausted ? JudgeExecutionEvent.EXHAUSTED : JudgeExecutionEvent.RETRY_SCHEDULED, code.name(), now);
        if (exhausted) emit(task, submissions.selectById(submission.getId()), now);
    }

    private boolean owned(JudgeAttempt attempt, OwnedWrite write) {
        return Boolean.TRUE.equals(transactions.execute(transaction -> {
            var task = lockTask(attempt.taskId());
            if (task == null || task.getState() != JudgeTaskState.RUNNING
                    || !Objects.equals(task.getLeaseOwner(), attempt.owner()) || task.getFencingToken() != attempt.token()
                    || !Objects.equals(task.getSubmissionId(), attempt.submissionId()) || task.getEvaluationRound() != attempt.round()) return false;
            var submission = lockSubmission(attempt.submissionId());
            var now = tasks.databaseNow();
            if (!current(task, submission) || task.getLeaseUntil() == null || !task.getLeaseUntil().isAfter(now)) return false;
            return write.apply(task, submission, now);
        }));
    }

    private JudgeTaskEntity lockTask(String id) {
        return tasks.selectOne(Wrappers.<JudgeTaskEntity>lambdaQuery().eq(JudgeTaskEntity::getId, id).last("FOR UPDATE"));
    }

    private SubmissionEntity lockSubmission(Long id) {
        return submissions.selectOne(Wrappers.<SubmissionEntity>lambdaQuery().eq(SubmissionEntity::getId, id).last("FOR UPDATE"));
    }

    private boolean current(JudgeTaskEntity task, SubmissionEntity submission) {
        return submission != null && Objects.equals(task.getEvaluationRound(), submission.getRejudgeRound())
                && !List.of("FINISHED", "FAILED").contains(submission.getStatus());
    }

    private void supersede(JudgeTaskEntity task, LocalDateTime now) {
        release(task, JudgeTaskState.DONE, now);
        audit(task, JudgeExecutionEvent.SUPERSEDED, null, now);
    }

    private void release(JudgeTaskEntity task, JudgeTaskState state, LocalDateTime now) {
        task.setState(state);
        task.setLeaseOwner(null);
        task.setLeaseUntil(null);
        task.setUpdatedAt(now);
        // Explicit NULLs are required: MyBatis-Plus updateById skips nullable properties.
        tasks.update(null, Wrappers.<JudgeTaskEntity>lambdaUpdate().eq(JudgeTaskEntity::getId, task.getId())
                .set(JudgeTaskEntity::getState, state).set(JudgeTaskEntity::getLeaseOwner, null)
                .set(JudgeTaskEntity::getLeaseUntil, null).set(JudgeTaskEntity::getUpdatedAt, now)
                .set(JudgeTaskEntity::getNextExecutionAt, task.getNextExecutionAt())
                .set(JudgeTaskEntity::getMaxAttempts, task.getMaxAttempts())
                .set(JudgeTaskEntity::getLastExecutionError, task.getLastExecutionError()));
    }

    private void audit(JudgeTaskEntity task, JudgeExecutionEvent event, String reason, LocalDateTime now) {
        if (tasks.executionAudit(task, event.name(), null, null, reason, now) != 1) throw new IllegalStateException("Execution audit was not saved");
    }

    private void emit(JudgeTaskEntity task, SubmissionEntity submission, LocalDateTime now) {
        if (tasks.resultEvent(UUID.randomUUID().toString(), task, submission, now) != 1) throw new IllegalStateException("Result event was not saved");
        leaderboard.append(submission.getId());
        log.info("Submission result staged: task={}, submission={}, round={}, attempt={}, instance={}",
                task.getId(),submission.getId(),task.getEvaluationRound(),task.getFencingToken(),ProcessHandle.current().pid());
    }

    @FunctionalInterface
    private interface OwnedWrite { boolean apply(JudgeTaskEntity task, SubmissionEntity submission, LocalDateTime now); }
}
