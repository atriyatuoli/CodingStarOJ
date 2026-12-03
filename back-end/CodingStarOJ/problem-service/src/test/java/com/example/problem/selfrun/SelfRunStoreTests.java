package com.example.problem.selfrun;

import com.example.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class SelfRunStoreTests {
    @Test
    @EnabledIfEnvironmentVariable(named = "OJ_SELF_RUN_TEST_REDIS_PORT", matches = "[0-9]+")
    void redisSharesAdmissionReplayAndFencesLateWorkers() {
        var config = new RedisStandaloneConfiguration(System.getenv().getOrDefault("OJ_SELF_RUN_TEST_REDIS_HOST", "localhost"),
                Integer.parseInt(System.getenv("OJ_SELF_RUN_TEST_REDIS_PORT")));
        var password = System.getenv("OJ_SELF_RUN_TEST_REDIS_PASSWORD");
        if (password != null && !password.isBlank()) config.setPassword(password);
        var connections = new LettuceConnectionFactory(config);
        connections.afterPropertiesSet();
        try {
            var redis = new StringRedisTemplate(connections);
            var prefix = "test-" + UUID.randomUUID();
            var json = new ObjectMapper();
            var store = new SelfRunStore(redis, json, prefix, Duration.ofSeconds(15), Duration.ofSeconds(20));
            assertThat(store.admit(17, "P1", "key", "hash", "first")).isEqualTo("first");
            assertThat(store.admit(17, "P1", "key", "hash", "retry")).isEqualTo("first");
            expectCode(409, () -> store.admit(17, "P1", "key", "changed", "other"));
            expectCode(429, () -> store.admit(17, "P2", "fresh", "hash2", "second"));
            expectCode(404, () -> store.get(18, "P1", "first"));
            expectCode(404, () -> store.get(17, "P2", "first"));
            store.running(17, "P1", "first");
            assertThat(store.get(17, "P1", "first").status()).isEqualTo("RUNNING");
            var firstResult = new SelfRunResult("first", "SUCCEEDED", "3\n", "", "", 2L, 80L);
            store.finish(17, "P1", "first", firstResult);
            assertThat(store.get(17, "P1", "first")).isEqualTo(firstResult);

            var shortLease = new SelfRunStore(redis, json, prefix, Duration.ofMillis(150), Duration.ofSeconds(20));
            shortLease.admit(17, "P1", "interrupted", "hash", "stale");
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4)).untilAsserted(() ->
                    assertThat(store.get(17, "P1", "stale").status()).isEqualTo("SYSTEM_ERROR"));
            store.admit(17, "P2", "fresh", "hash2", "second");
            store.finish(17, "P1", "stale", new SelfRunResult("stale", "SUCCEEDED", "late", "", "", 0L, 0L));
            assertThat(store.get(17, "P1", "stale").status()).isEqualTo("SYSTEM_ERROR");
            expectCode(429, () -> store.admit(17, "P3", "third", "hash3", "third"));
            var done = new SelfRunResult("second", "SUCCEEDED", "3\n", "", "", 2L, 80L);
            store.finish(17, "P2", "second", done);
            assertThat(store.get(17, "P2", "second")).isEqualTo(done);
            assertThat(store.admit(17, "P2", "fresh", "hash2", "retry")).isEqualTo("second");
            assertThat(store.admit(17, "P3", "third", "hash3", "third")).isEqualTo("third");
        } finally {
            connections.destroy();
        }
    }

    private void expectCode(int code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getCode()).isEqualTo(code));
    }
}
