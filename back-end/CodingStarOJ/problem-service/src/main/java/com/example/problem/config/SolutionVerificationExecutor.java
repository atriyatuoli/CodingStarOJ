package com.example.problem.config;

import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.auth.AuthContext;
import org.slf4j.MDC;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.async.DeferredResult;

import java.util.function.Supplier;

/** Runs teacher verification outside servlet threads, with bounded admission and no waiting queue. */
@Component
public class SolutionVerificationExecutor implements AutoCloseable {
    private final SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("solution-verification-");

    public SolutionVerificationExecutor(JudgeProperties properties) {
        executor.setVirtualThreads(true);
        executor.setConcurrencyLimit(Math.max(1, properties.getMaxConcurrentJobs()));
        executor.setRejectTasksWhenLimitReached(true);
        executor.setTaskTerminationTimeout(5000);
    }

    public <T> DeferredResult<T> submit(Supplier<T> verification) {
        var caller = AuthContext.current();
        var context = MDC.getCopyOfContextMap();
        // Each sandbox call has its own deadline. A full suite may exceed the servlet async default.
        var result = new DeferredResult<T>(0L);
        try {
            executor.execute(() -> {
                try {
                    AuthContext.bind(caller);
                    if (context != null) MDC.setContextMap(context);
                    result.setResult(verification.get());
                } catch (Throwable failure) {
                    result.setErrorResult(failure);
                } finally {
                    AuthContext.clear();
                    MDC.clear();
                }
            });
        } catch (TaskRejectedException busy) {
            throw new BusinessException(503, "标程校验繁忙，请稍后重试");
        }
        return result;
    }

    @Override
    public void close() {
        executor.close();
    }
}
