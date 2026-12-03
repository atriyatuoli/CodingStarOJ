package com.example.user.auth;

import com.example.common.exception.BusinessException;
import com.example.common.properties.AuthProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class RedisLoginRateLimiterTests {
    @Test
    void unavailableStoreDoesNotAcknowledgeLoginSuccess() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.delete(anyString())).thenThrow(new DataAccessResourceFailureException("offline"));
        var limiter = new RedisLoginRateLimiter(redis, new AuthProperties(), "fixture");
        assertThatThrownBy(() -> limiter.recordSuccess("student")).isInstanceOfSatisfying(
                BusinessException.class, failure -> assertThat(failure.getCode()).isEqualTo(503));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OJ_LOGIN_TEST_REDIS_PORT", matches = "[0-9]+")
    void twoInstancesShareBothLocksAndSuccessOnlyClearsTheUser() {
        int port = Integer.parseInt(System.getenv("OJ_LOGIN_TEST_REDIS_PORT"));
        var connections = new LettuceConnectionFactory("127.0.0.1", port);
        connections.afterPropertiesSet();
        try {
            var settings = new AuthProperties();
            settings.setMaxLoginFailures(2);
            settings.setMaxLoginFailuresPerIp(2);
            settings.setLoginLockoutMinutes(1);
            String scope = "test:" + UUID.randomUUID();
            var first = new RedisLoginRateLimiter(new StringRedisTemplate(connections), settings, scope);
            var second = new RedisLoginRateLimiter(new StringRedisTemplate(connections), settings, scope);
            first.recordFailure("Student", "192.0.2.1");
            second.recordFailure("student", "192.0.2.1");
            assertThatThrownBy(() -> first.checkNotLocked("STUDENT", "192.0.2.2"))
                    .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(429));
            second.recordSuccess("student");
            assertThatCode(() -> first.checkNotLocked("student", "192.0.2.2")).doesNotThrowAnyException();
            assertThatThrownBy(() -> second.checkNotLocked("another", "192.0.2.1"))
                    .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(429));
        } finally {
            connections.destroy();
        }
    }
}
