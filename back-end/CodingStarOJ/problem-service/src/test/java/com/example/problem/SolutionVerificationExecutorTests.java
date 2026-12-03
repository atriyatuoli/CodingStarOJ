package com.example.problem;

import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import com.example.pojo.enums.UserRole;
import com.example.problem.config.SolutionVerificationExecutor;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SolutionVerificationExecutorTests {
    @Test
    void blockedVerificationReleasesCallerAndRejectsOverflow() throws Exception {
        var properties = new JudgeProperties();
        properties.setMaxConcurrentJobs(1);
        var teacher = new CurrentUser(10L, "teacher", "Teacher", UserRole.TEACHER);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = new SolutionVerificationExecutor(properties);
             var correlation = MDC.putCloseable("requestId", "verify-test")) {
            AuthContext.bind(teacher);
            var pending = executor.submit(() -> {
                started.countDown();
                try {
                    assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
                assertThat(Thread.currentThread().isVirtual()).isTrue();
                assertThat(AuthContext.current()).isEqualTo(teacher);
                return MDC.get("requestId");
            });
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(pending.hasResult()).isFalse();
                assertThatThrownBy(() -> executor.submit(() -> "unexpected"))
                        .isInstanceOfSatisfying(BusinessException.class, busy -> assertThat(busy.getCode()).isEqualTo(503));
            } finally {
                release.countDown();
            }
            var completed = new CountDownLatch(1);
            pending.setResultHandler(result -> completed.countDown());
            assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(pending.getResult()).isEqualTo("verify-test");
        } finally {
            AuthContext.clear();
        }
    }
}
