package com.example.server.config;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class ExecutorFactory {
    private ExecutorFactory() {
    }

    static ExecutorService fixedBounded(int workers, int queueCapacity, String threadNamePrefix) {
        ThreadFactory threadFactory = Thread.ofPlatform().name(threadNamePrefix, 1).factory();
        return new ThreadPoolExecutor(
                workers,
                workers,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                threadFactory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }
}