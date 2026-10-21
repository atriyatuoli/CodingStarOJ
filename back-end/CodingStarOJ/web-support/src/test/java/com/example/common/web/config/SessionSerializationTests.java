package com.example.common.web.config;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.security.web.csrf.DefaultCsrfToken;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionSerializationTests {
    private final RedisSerializer<Object> serializer = new SessionConfig().springSessionDefaultRedisSerializer();

    @Test
    void independentlyConfiguredReadersUnderstandIdentityMetadataAndCsrfState() {
        var reader = new SessionConfig().springSessionDefaultRedisSerializer();
        for (Object value : new Object[]{"1", "9007199254740993", 43_200, 1_792_540_800_000L}) {
            assertThat(reader.deserialize(serializer.serialize(value))).isEqualTo(value);
        }
        var csrf = new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", "session-bound-secret");
        var restored = (DefaultCsrfToken) reader.deserialize(serializer.serialize(csrf));
        assertThat(restored.getHeaderName()).isEqualTo("X-CSRF-TOKEN");
        assertThat(restored.getToken()).isEqualTo("session-bound-secret");
        assertThat(new String(serializer.serialize("1"), StandardCharsets.UTF_8)).isEqualTo("\"1\"");
    }

    @Test
    void sessionJsonCannotInstantiateArbitraryApplicationOrJdkClasses() {
        for (String type : new String[]{"com.example.pojo.entity.UserEntity", "java.io.File"}) {
            byte[] json = ("{\"@class\":\"" + type + "\",\"path\":\"private\"}").getBytes(StandardCharsets.UTF_8);
            assertThatThrownBy(() -> serializer.deserialize(json)).isInstanceOf(RuntimeException.class);
        }
    }
}
