package com.example.server.judge;

import com.example.common.properties.JudgeProperties;
import com.example.server.judge.remote.SandboxSlots;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class SandboxSlotsTests {
    @Test
    void secondTaskWaitsUntilTheFirstTaskReleasesTheOnlySlot() throws Exception {
        JudgeProperties properties = new JudgeProperties();
        properties.setMaxConcurrentJobs(1);
        SandboxSlots slots = new SandboxSlots(properties);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        // Signalled after the second task LEFT slots.run(), so the permit assertion below cannot
        // race the release in its finally block.
        CountDownLatch secondFinished = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            executor.submit(() -> slots.run(() -> {
                entered.countDown();
                await(release);
            }));
            assertThat(entered.await(1, TimeUnit.SECONDS)).isTrue();
            executor.submit(() -> {
                slots.run(secondEntered::countDown);
                secondFinished.countDown();
            });
            assertThat(secondEntered.await(100, TimeUnit.MILLISECONDS)).isFalse();
            release.countDown();
            assertThat(secondEntered.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(secondFinished.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(slots.availablePermits()).isEqualTo(1);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    private void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
