package com.example.problem.ai.task;

import com.example.common.properties.AiGenerationProperties;
import com.example.problem.service.impl.AiProblemGenerationServiceImpl;
import com.example.problem.service.impl.AiTestGenerationServiceImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;

/** Timers only hand off work. Model/sandbox execution cannot occupy a lease-renewal thread. */
@Component
public class AiTaskWorker {
    private static final Logger log = LoggerFactory.getLogger(AiTaskWorker.class);
    private final AiTaskStore tasks;
    private final AiTaskProperties properties;
    private final AiTestGenerationServiceImpl inputs;
    private final AiProblemGenerationServiceImpl problems;
    private final ExecutorService executor;
    private final Semaphore capacity;
    private final Set<String> scheduled = ConcurrentHashMap.newKeySet();
    private final Set<AiTaskClaim> running = ConcurrentHashMap.newKeySet();

    public AiTaskWorker(AiTaskStore tasks, AiTaskProperties properties, AiGenerationProperties generation,
                        AiTestGenerationServiceImpl inputs, AiProblemGenerationServiceImpl problems,
                        @Qualifier("aiGenerationExecutor") ExecutorService executor) {
        this.tasks = tasks;
        this.properties = properties;
        this.inputs = inputs;
        this.problems = problems;
        this.executor = executor;
        capacity = new Semaphore(Math.max(1, generation.getMaxConcurrentJobs()));
    }

    @Scheduled(fixedDelayString = "${ai.dispatch.poll-ms:1000}", scheduler = "aiDispatchScheduler")
    public void poll() {
        if (!properties.isWorkerEnabled()) return;
        try {
            tasks.recoverExpired();
            for (String id : tasks.ready()) {
                if (!capacity.tryAcquire()) break;
                if (!scheduled.add(id)) { capacity.release(); continue; }
                try { executor.execute(() -> execute(id)); }
                catch (RuntimeException rejected) { scheduled.remove(id); capacity.release(); }
            }
        } catch (RuntimeException unavailable) {
            log.warn("AI task scan deferred; persisted tasks remain recoverable");
        }
    }

    private void execute(String id) {
        AiTaskClaim claim = null;
        try {
            claim = tasks.claim(id);
            if (claim == null) return;
            running.add(claim);
            if (claim.kind().equals("INPUT")) inputs.execute(claim);
            else problems.execute(claim);
        } catch (AiTaskStore.StaleClaimException stale) {
            log.info("Discarding late AI task response: task={}", id);
        } catch (Exception failure) {
            if (claim != null) {
                try { tasks.failed(claim, failure); }
                catch (AiTaskStore.StaleClaimException stale) { log.info("Discarding stale AI task failure: task={}", id); }
                catch (RuntimeException unavailable) { log.warn("AI task outcome not committed; lease recovery will determine replay safety: task={}", id); }
            }
        } finally {
            if (claim != null) running.remove(claim);
            scheduled.remove(id);
            capacity.release();
        }
    }

    @Scheduled(fixedDelayString = "${ai.dispatch.renew-ms:5000}", scheduler = "aiLeaseScheduler")
    public void renew() {
        for (AiTaskClaim claim : running) {
            try {
                if (!tasks.renew(claim)) running.remove(claim);
            } catch (RuntimeException unavailable) {
                // Never extend an expired lease when the database becomes available again.
                log.warn("AI task renewal deferred: task={}", claim.generationId());
            }
        }
    }
}
