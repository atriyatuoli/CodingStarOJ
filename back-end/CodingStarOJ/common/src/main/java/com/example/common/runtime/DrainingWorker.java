package com.example.common.runtime;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.Ordered;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** Stop claims and renew owned attempts during a bounded drain. Remote cancellation is never assumed. */
@Slf4j
public abstract class DrainingWorker implements SmartLifecycle, ApplicationContextAware,
        ApplicationListener<ContextClosedEvent>, Ordered {
    protected volatile boolean stopping;
    private volatile boolean running;
    private ApplicationContext context;
    private ScheduledExecutorService renewal;
    private long deadline;
    private boolean draining;
    @Value("${RUNTIME_DRAIN_SECONDS:30}") private int drainSeconds = 30;
    @Value("${RUNTIME_INSTANCE_ID:unmanaged}") protected String instance = "unmanaged";
    protected abstract int inFlight();
    protected abstract void renewInFlight();
    protected abstract long renewalIntervalMs();

    @Override public int getPhase() { return Integer.MAX_VALUE - 1024; }
    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }
    @Override public boolean isRunning() { return running; }
    @Override public void setApplicationContext(ApplicationContext context) { this.context = context; }
    @Override public void start() { stopping = false; draining = false; running = true; }

    @Override public void onApplicationEvent(ContextClosedEvent event) {
        if (event.getApplicationContext() == context) beginDraining();
    }

    private synchronized void beginDraining() {
        if (draining) return;
        draining = true;
        stopping = true;
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.clamp(drainSeconds, 1, 60));
        // Start at the closing event: schedulers are cancelled here and Nacos can
        // wait before SmartLifecycle.stop is reached. Child contexts must not drain us.
        renewal = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("drain-lease").factory());
        renewal.scheduleWithFixedDelay(() -> {
            if (System.nanoTime() < deadline) renewInFlight();
            else renewal.shutdown();
        }, 0, Math.max(1, renewalIntervalMs()), TimeUnit.MILLISECONDS);
        log.info("worker.draining instance={} remaining={}", instance, inFlight());
    }

    @Override public void stop(Runnable callback) {
        beginDraining();
        Thread.ofVirtual().name("worker-drain").start(() -> {
            try {
                while (inFlight() > 0 && System.nanoTime() < deadline) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
                log.info("worker.drain instance={} remaining={} remoteCancellationConfirmed=false", instance, inFlight());
            } finally {
                renewal.shutdownNow();
                running = false;
                callback.run();
            }
        });
    }

    @Override public void stop() {
        var complete = new CountDownLatch(1);
        stop(complete::countDown);
        try { complete.await(Math.clamp(drainSeconds, 1, 60) + 1, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
