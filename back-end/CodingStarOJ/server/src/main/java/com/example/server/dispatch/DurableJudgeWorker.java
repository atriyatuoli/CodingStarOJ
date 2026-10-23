package com.example.server.dispatch;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.entity.JudgeTaskEntity;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.JudgeTaskState;
import com.example.pojo.enums.SubmissionStatus;
import com.example.server.mapper.JudgeTaskMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.JudgeService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;

/** Only READY rows are claimed. Running-job leases/recovery are introduced in ticket 10. */
@Component
public class DurableJudgeWorker {
    private final JudgeTaskMapper tasks;
    private final SubmissionMapper submissions;
    private final JudgeService judge;
    private final ExecutorService executor;
    private final JudgeDispatchProperties properties;
    private final Semaphore slots;

    public DurableJudgeWorker(JudgeTaskMapper tasks, SubmissionMapper submissions, JudgeService judge,
                              @Qualifier("judgeExecutor") ExecutorService executor,
                              JudgeDispatchProperties properties, JudgeProperties judgeProperties) {
        this.tasks = tasks;
        this.submissions = submissions;
        this.judge = judge;
        this.executor = executor;
        this.properties = properties;
        this.slots = new Semaphore(Math.max(1, judgeProperties.getMaxConcurrentJobs()));
    }

    @Scheduled(fixedDelayString = "${judge.dispatch.poll-ms:1000}", scheduler = "judgeDispatchScheduler")
    public void dispatchReady() {
        if (!properties.isWorkerEnabled() || slots.availablePermits() == 0) return;
        var ready = tasks.selectList(Wrappers.<JudgeTaskEntity>lambdaQuery().eq(JudgeTaskEntity::getState, JudgeTaskState.READY)
                .orderByAsc(JudgeTaskEntity::getReceivedAt, JudgeTaskEntity::getId)
                .last("LIMIT " + Math.min(slots.availablePermits(), properties.getBatchSize())));
        for (JudgeTaskEntity task : ready) {
            if (!slots.tryAcquire()) break;
            boolean handedOff = false;
            try {
                if (tasks.update(null, Wrappers.<JudgeTaskEntity>lambdaUpdate().eq(JudgeTaskEntity::getId, task.getId())
                        .eq(JudgeTaskEntity::getState, JudgeTaskState.READY).set(JudgeTaskEntity::getState, JudgeTaskState.RUNNING)
                        .setSql("updated_at = CURRENT_TIMESTAMP(6)")) != 1) continue;
                executor.execute(() -> execute(task));
                handedOff = true;
            } catch (RejectedExecutionException ex) {
                tasks.update(null, Wrappers.<JudgeTaskEntity>lambdaUpdate().eq(JudgeTaskEntity::getId, task.getId())
                        .eq(JudgeTaskEntity::getState, JudgeTaskState.RUNNING).set(JudgeTaskEntity::getState, JudgeTaskState.READY));
            } finally {
                if (!handedOff) slots.release();
            }
        }
    }

    private void execute(JudgeTaskEntity task) {
        try {
            SubmissionEntity row = submissions.selectById(task.getSubmissionId());
            if (row != null && task.getEvaluationRound().equals(row.getRejudgeRound()) && SubmissionStatus.QUEUED.name().equals(row.getStatus())) {
                tasks.update(null, Wrappers.<JudgeTaskEntity>lambdaUpdate().eq(JudgeTaskEntity::getId, task.getId())
                        .setSql("execution_attempts = execution_attempts + 1"));
                judge.judge(task.getSubmissionId());
            }
            row = submissions.selectById(task.getSubmissionId());
            if (row == null || !task.getEvaluationRound().equals(row.getRejudgeRound())
                    || Set.of(SubmissionStatus.FINISHED.name(), SubmissionStatus.FAILED.name()).contains(row.getStatus())) {
                tasks.update(null, Wrappers.<JudgeTaskEntity>lambdaUpdate().eq(JudgeTaskEntity::getId, task.getId())
                        .eq(JudgeTaskEntity::getState, JudgeTaskState.RUNNING).set(JudgeTaskEntity::getState, JudgeTaskState.DONE)
                        .setSql("updated_at = CURRENT_TIMESTAMP(6)"));
            }
        } finally {
            slots.release();
        }
    }
}
