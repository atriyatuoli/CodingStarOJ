package com.example.user.auth;

import com.example.common.exception.BusinessException;
import com.example.common.properties.AuthProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * In-memory failed-login throttle for the current single user-service instance.
 * <p>
 * Two counters are kept, because they stop different attacks:
 * <ul>
 *   <li>by username — a distributed credential-stuffing run against one account;</li>
 *   <li>by client IP — one source rotating usernames, which no username counter would ever see.</li>
 * </ul>
 * Locking out is checked <em>before</em> the password is verified. That ordering is the point:
 * every attempt otherwise costs the server a PBKDF2 run of ~120k iterations, which makes the login
 * endpoint a cheap way to starve the judge of CPU ({@code judge.max-concurrent-jobs} is only 2).
 * <p>
 * Restarting this process clears these counters; Redis-backed login sessions remain valid.
 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "auth.login-counter-store", havingValue = "memory")
public class LoginRateLimiter implements LoginThrottle {
    /**
     * Backstop against an attacker rotating usernames to grow the map without bound. Stale entries
     * are swept once this many keys are tracked; ~20k entries is around a megabyte.
     */
    private static final int SWEEP_THRESHOLD = 20_000;

    private static final String USERNAME_PREFIX = "u:";
    private static final String IP_PREFIX = "ip:";

    private final AuthProperties properties;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, Counter> counters = new ConcurrentHashMap<>();

    // Explicitly marked: with two constructors and neither annotated, Spring falls back to
    // looking for a no-arg one and fails to create the bean at startup.
    @Autowired
    public LoginRateLimiter(AuthProperties properties) {
        this(properties, System::currentTimeMillis);
    }

    /** Clock seam so lockout expiry can be tested without sleeping. */
    public LoginRateLimiter(AuthProperties properties, LongSupplier clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Rejects the attempt when either the username or the client IP is currently locked out.
     * Call this before touching the database or the password hasher.
     *
     * @throws BusinessException 429 while locked
     */
    public void checkNotLocked(String username, String clientIp) {
        long now = clock.getAsLong();
        long remaining = Math.max(
                remainingLockMillis(usernameKey(username), now),
                remainingLockMillis(ipKey(clientIp), now));
        if (remaining <= 0) return;
        long minutes = (remaining + 59_999) / 60_000;
        // The same message whether or not the username exists, so the lockout is not an oracle.
        throw new BusinessException(429, "Too many failed login attempts. Try again in " + minutes + " minute(s).");
    }

    public void recordFailure(String username, String clientIp) {
        long now = clock.getAsLong();
        registerFailure(usernameKey(username), properties.getMaxLoginFailures(), now);
        registerFailure(ipKey(clientIp), properties.getMaxLoginFailuresPerIp(), now);
        sweepIfCrowded(now);
    }

    /**
     * Clears the username counter once credentials check out. The IP counter is deliberately left
     * to expire on its own — an attacker holds at least one working account, so resetting it on
     * success would give them a free way to keep the per-IP cap from ever tripping.
     */
    public void recordSuccess(String username) {
        counters.remove(usernameKey(username));
    }

    private void registerFailure(String key, int threshold, long now) {
        if (threshold <= 0) return;
        long window = windowMillis();
        counters.compute(key, (ignored, existing) -> {
            // lockedUntil is always lastFailureAt + window, so an expired window implies an
            // expired lock: starting fresh here can never discard a lock that is still in force.
            Counter counter = existing == null || now - existing.lastFailureAt > window ? new Counter() : existing;
            counter.lastFailureAt = now;
            counter.failures++;
            if (counter.failures >= threshold) {
                counter.lockedUntil = now + window;
                counter.failures = 0;
            }
            return counter;
        });
    }

    private long remainingLockMillis(String key, long now) {
        Counter counter = counters.get(key);
        return counter == null ? 0L : Math.max(counter.lockedUntil - now, 0L);
    }

    private void sweepIfCrowded(long now) {
        if (counters.size() < SWEEP_THRESHOLD) return;
        long window = windowMillis();
        counters.entrySet().removeIf(entry -> isExpired(entry, now, window));
    }

    private boolean isExpired(Map.Entry<String, Counter> entry, long now, long window) {
        Counter counter = entry.getValue();
        return counter.lockedUntil <= now && now - counter.lastFailureAt > window;
    }

    private long windowMillis() {
        return Math.max(properties.getLoginLockoutMinutes(), 0) * 60_000L;
    }

    private String usernameKey(String username) {
        // Usernames match case-insensitively here so that varying the case cannot reset the count.
        return USERNAME_PREFIX + (username == null ? "" : username.toLowerCase(Locale.ROOT));
    }

    private String ipKey(String clientIp) {
        return IP_PREFIX + (clientIp == null || clientIp.isBlank() ? "unknown" : clientIp);
    }

    /** Mutated only inside {@code compute}, which holds the bin lock; read outside it, hence volatile. */
    private static final class Counter {
        private volatile int failures;
        private volatile long lastFailureAt;
        private volatile long lockedUntil;
    }
}
