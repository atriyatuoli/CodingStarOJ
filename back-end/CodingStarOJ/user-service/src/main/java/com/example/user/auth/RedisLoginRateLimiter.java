package com.example.user.auth;

import cn.hutool.crypto.digest.DigestUtil;
import com.example.common.exception.BusinessException;
import com.example.common.properties.AuthProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

@Component
@ConditionalOnProperty(name = "auth.login-counter-store", havingValue = "redis", matchIfMissing = true)
public class RedisLoginRateLimiter implements LoginThrottle {
    private static final DefaultRedisScript<Long> REMAINING = new DefaultRedisScript<>("""
            local remaining = 0
            for _,key in ipairs(KEYS) do
                if redis.call('GET', key) == 'locked' then
                    remaining = math.max(remaining, redis.call('PTTL', key))
                end
            end
            return remaining
            """, Long.class);
    private static final DefaultRedisScript<Long> FAILURE = new DefaultRedisScript<>("""
            for i,key in ipairs(KEYS) do
                local limit = tonumber(ARGV[i])
                if limit > 0 and redis.call('GET', key) ~= 'locked' then
                    local count = redis.call('INCR', key)
                    if count >= limit then redis.call('SET', key, 'locked') end
                    redis.call('PEXPIRE', key, ARGV[3])
                end
            end
            return 1
            """, Long.class);
    private final StringRedisTemplate redis;
    private final AuthProperties settings;
    private final String prefix;

    public RedisLoginRateLimiter(StringRedisTemplate redis, AuthProperties settings,
                                 @Value("${spring.session.data.redis.namespace:codingstar:session:v1}") String namespace) {
        this.redis = redis;
        this.settings = settings;
        this.prefix = namespace + ":{login-throttle}:";
    }

    @Override
    public void checkNotLocked(String username, String clientIp) {
        long remaining = execute(REMAINING, keys(username, clientIp));
        if (remaining > 0) throw new BusinessException(429, "Too many failed login attempts. Try again in "
                + ((remaining + 59_999) / 60_000) + " minute(s).");
    }

    @Override
    public void recordFailure(String username, String clientIp) {
        long window = settings.getLoginLockoutMinutes() * 60_000L;
        if (window <= 0) return;
        execute(FAILURE, keys(username, clientIp), Integer.toString(settings.getMaxLoginFailures()),
                Integer.toString(settings.getMaxLoginFailuresPerIp()), Long.toString(window));
    }

    @Override
    public void recordSuccess(String username) {
        try {
            redis.delete(userKey(username));
        } catch (DataAccessException unavailable) {
            throw unavailable();
        }
    }

    private long execute(DefaultRedisScript<Long> script, List<String> keys, String... arguments) {
        try {
            Long result = redis.execute(script, keys, (Object[]) arguments);
            if (result == null) throw unavailable();
            return result;
        } catch (DataAccessException unavailable) {
            throw unavailable();
        }
    }

    private List<String> keys(String username, String clientIp) {
        return List.of(userKey(username), prefix + "ip:" + DigestUtil.sha256Hex(clientIp));
    }

    private String userKey(String username) {
        return prefix + "user:" + DigestUtil.sha256Hex(username.toLowerCase(Locale.ROOT));
    }

    private BusinessException unavailable() {
        return new BusinessException(503, "Login rate limiter unavailable");
    }
}
