package com.example.submission.dispatch;

import com.example.common.properties.JudgeProperties;
import com.example.submission.service.JudgeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;

@Component
public class DurableJudgeWorker extends com.example.common.runtime.DrainingWorker {
    private static final Logger log = LoggerFactory.getLogger(DurableJudgeWorker.class);
    private final JudgeExecutionStore executions;
    private final JudgeService judge;
    private final ExecutorService executor;
    private final JudgeDispatchProperties properties;
    private final JudgeExecutionProperties executionProperties;
    private final Semaphore slots;
    private final String owner = UUID.randomUUID().toString();
    private final Set<JudgeAttempt> active = ConcurrentHashMap.newKeySet();

    public DurableJudgeWorker(JudgeExecutionStore executions, JudgeService judge,
                              @Qualifier("judgeExecutor") ExecutorService executor,
                              JudgeDispatchProperties properties, JudgeProperties judgeProperties,
                              JudgeExecutionProperties executionProperties) {
        this.executions = executions;
        this.judge = judge;
        this.executor = executor;
        this.properties = properties;
        this.executionProperties = executionProperties;
        this.slots = new Semaphore(Math.max(1, judgeProperties.getMaxConcurrentJobs()));
    }

    @Scheduled(fixedDelayString = "${judge.dispatch.poll-ms:1000}", scheduler = "judgeDispatchScheduler")
    public void dispatchReady() {
        if (stopping || !properties.isWorkerEnabled()) return;
        executions.recoverExpired(properties.getBatchSize());
        if (slots.availablePermits() == 0) return;
        for (var task : executions.ready(Math.min(slots.availablePermits(), properties.getBatchSize()))) {
            if (stopping) break;
            if (!slots.tryAcquire()) break;
            JudgeAttempt attempt = null;
            boolean handedOff = false;
            try {
                attempt = executions.claim(task.getId(), owner);
                if (attempt == null) continue;
                var claimed = attempt;
                active.add(claimed);
                executor.execute(() -> execute(claimed));
                handedOff = true;
            } catch (RejectedExecutionException ex) {
                if (attempt != null) executions.releaseRejected(attempt);
            } finally {
                if (!handedOff) {
                    if (attempt != null) active.remove(attempt);
                    slots.release();
                }
            }
        }
    }

    @Scheduled(fixedDelayString = "${judge.execution.renew-ms:5000}", scheduler = "judgeLeaseScheduler")
    public void renewActive() {
        for (var attempt : active) {
            try {
                if (!executions.renew(attempt)) log.warn("Judge ownership ended: task={}, round={}, attempt={}", attempt.taskId(), attempt.round(), attempt.token());
            } catch (RuntimeException ex) {
                log.warn("Judge lease renewal deferred: task={}, round={}, attempt={}", attempt.taskId(), attempt.round(), attempt.token());
            }
        }
    }

    private void execute(JudgeAttempt attempt) {
        long started = System.nanoTime();
        try (var ignored = org.slf4j.MDC.putCloseable("requestId", UUID.randomUUID().toString())) {
            log.info("judge.attempt task={} submission={} round={} attempt={} owner={} instance={} requestId={}", attempt.taskId(),
                    attempt.submissionId(), attempt.round(), attempt.token(), attempt.owner(), instance, com.example.common.http.ServiceHeaders.currentRequestId());
            if (executions.start(attempt)) judge.judge(attempt);
        } finally {
            log.info("judge.attempt.finished task={} submission={} round={} attempt={} durationMs={}", attempt.taskId(),
                    attempt.submissionId(), attempt.round(), attempt.token(), java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            active.remove(attempt);
            slots.release();
        }
    }

    @Override protected int inFlight() { return active.size(); }
    @Override protected void renewInFlight() { renewActive(); }
    @Override protected long renewalIntervalMs() { return executionProperties.getRenewMs(); }
}
