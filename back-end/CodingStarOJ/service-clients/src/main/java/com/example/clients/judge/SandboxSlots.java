package com.example.clients.judge;

import com.example.common.properties.JudgeProperties;
import org.springframework.stereotype.Component;

import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.Optional;

/**
 * The single admission gate for anything that runs code on the judge machine.
 * <p>
 * {@code judge.max-concurrent-jobs} used to be enforced only by the size of the judge thread pool,
 * which meant every other caller bypassed it entirely — reference-solution runs in particular
 * executed straight off the Tomcat request thread, so the real concurrency on the judge host had
 * no ceiling at all. Routing every workspace lifecycle through these permits restores one budget
 * shared by student judging and AI test generation alike.
 * <p>
 * Permits are fair, so a submission queued behind a generation batch waits for that batch and not
 * indefinitely.
 */
@Component
public class SandboxSlots {
    private final Semaphore permits;

    public SandboxSlots(JudgeProperties properties) {
        this.permits = new Semaphore(Math.max(1, properties.getMaxConcurrentJobs()), true);
    }

    /**
     * Runs {@code work} while holding one permit. Wrap a whole workspace lifecycle (create,
     * compile, run, tear down) in a single call rather than each Docker request: holding the
     * permit for the entire lifecycle is what actually bounds load on the judge host.
     */
    public <T> T call(Callable<T> work) throws Exception {
        acquire();
        try {
            return work.call();
        } finally {
            permits.release();
        }
    }

    /** Best-effort work yields to already queued callers and never waits for a permit. */
    public <T> Optional<T> tryCall(Callable<T> work) throws Exception {
        if (!permits.tryAcquire(0, TimeUnit.NANOSECONDS)) return Optional.empty();
        try {
            return Optional.of(work.call());
        } finally {
            permits.release();
        }
    }

    public void run(Runnable work) {
        acquire();
        try {
            work.run();
        } finally {
            permits.release();
        }
    }

    /** Permits currently free. Exposed for the health endpoint and tests, not for gating logic. */
    public int availablePermits() {
        return permits.availablePermits();
    }

    private void acquire() {
        try {
            permits.acquire();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a judge slot", ex);
        }
    }
}
