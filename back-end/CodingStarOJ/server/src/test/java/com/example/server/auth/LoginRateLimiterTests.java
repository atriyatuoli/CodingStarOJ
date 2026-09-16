package com.example.server.auth;

import com.example.common.exception.BusinessException;
import com.example.common.properties.AuthProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The throttle is what stops /api/auth/login from doubling as a credential-stuffing target and as
 * a CPU drain — every unthrottled attempt costs the server a 120k-iteration PBKDF2 run.
 */
class LoginRateLimiterTests {
    private static final String IP = "10.0.0.1";
    private static final String OTHER_IP = "10.0.0.2";

    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private AuthProperties properties;
    private LoginRateLimiter limiter;

    @BeforeEach
    void setUp() {
        properties = new AuthProperties();
        properties.setMaxLoginFailures(3);
        properties.setMaxLoginFailuresPerIp(10);
        properties.setLoginLockoutMinutes(15);
        limiter = new LoginRateLimiter(properties, clock::get);
    }

    private void advanceMinutes(long minutes) {
        clock.addAndGet(minutes * 60_000L);
    }

    private void failTimes(int times, String username, String ip) {
        for (int i = 0; i < times; i++) {
            limiter.recordFailure(username, ip);
        }
    }

    @Test
    void staysOpenBelowTheThreshold() {
        failTimes(2, "student", IP);

        assertThatCode(() -> limiter.checkNotLocked("student", IP)).doesNotThrowAnyException();
    }

    @Test
    void locksTheUsernameOnceTheThresholdIsReached() {
        failTimes(3, "student", IP);

        assertThatThrownBy(() -> limiter.checkNotLocked("student", IP))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(429));
    }

    @Test
    void theLockLiftsAfterTheConfiguredWindow() {
        failTimes(3, "student", IP);
        advanceMinutes(14);

        assertThatThrownBy(() -> limiter.checkNotLocked("student", IP)).isInstanceOf(BusinessException.class);

        advanceMinutes(2);
        assertThatCode(() -> limiter.checkNotLocked("student", IP)).doesNotThrowAnyException();
    }

    /** The point of the lockout is that a legitimate owner is not permanently shut out. */
    @Test
    void aCorrectPasswordClearsTheUsernameCounter() {
        failTimes(2, "student", IP);
        limiter.recordSuccess("student");

        failTimes(2, "student", IP);
        assertThatCode(() -> limiter.checkNotLocked("student", IP)).doesNotThrowAnyException();

        limiter.recordFailure("student", IP);
        assertThatThrownBy(() -> limiter.checkNotLocked("student", IP)).isInstanceOf(BusinessException.class);
    }

    /**
     * A success must not reset the per-IP counter: the attacker owns at least one working account,
     * so it would hand them a free way to keep the IP cap from ever tripping.
     */
    @Test
    void aCorrectPasswordDoesNotClearTheIpCounter() {
        properties.setMaxLoginFailures(100);
        properties.setMaxLoginFailuresPerIp(3);

        failTimes(2, "student", IP);
        limiter.recordSuccess("student");
        limiter.recordFailure("student", IP);

        assertThatThrownBy(() -> limiter.checkNotLocked("someone-else", IP))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void changingTheCaseOfTheUsernameDoesNotResetTheCount() {
        limiter.recordFailure("student", IP);
        limiter.recordFailure("Student", IP);
        limiter.recordFailure("STUDENT", IP);

        assertThatThrownBy(() -> limiter.checkNotLocked("sTuDeNt", IP)).isInstanceOf(BusinessException.class);
    }

    @Test
    void lockingOneAccountLeavesOtherAccountsAlone() {
        failTimes(3, "student", IP);

        assertThatCode(() -> limiter.checkNotLocked("teacher", IP)).doesNotThrowAnyException();
    }

    /** A username counter alone never sees an attacker who tries a different account every time. */
    @Test
    void theIpCounterCatchesAnAttackerRotatingUsernames() {
        for (int i = 0; i < 10; i++) {
            limiter.recordFailure("victim" + i, IP);
        }

        assertThatThrownBy(() -> limiter.checkNotLocked("a-name-never-tried", IP))
                .isInstanceOf(BusinessException.class);
        // Only that source is locked; the rest of the class can still log in.
        assertThatCode(() -> limiter.checkNotLocked("a-name-never-tried", OTHER_IP)).doesNotThrowAnyException();
    }

    @Test
    void perIpCountingIsOffWhenTheThresholdIsZero() {
        properties.setMaxLoginFailuresPerIp(0);
        for (int i = 0; i < 50; i++) {
            limiter.recordFailure("victim" + i, IP);
        }

        assertThatCode(() -> limiter.checkNotLocked("a-name-never-tried", IP)).doesNotThrowAnyException();
    }

    /** The lockout fires on any username string, so it cannot be used to probe which accounts exist. */
    @Test
    void theLockoutMessageRevealsNothingAboutTheAccount() {
        failTimes(3, "no-such-user", IP);

        assertThatThrownBy(() -> limiter.checkNotLocked("no-such-user", IP))
                .hasMessageNotContaining("no-such-user")
                .hasMessageContaining("Too many failed login attempts");
    }
}
