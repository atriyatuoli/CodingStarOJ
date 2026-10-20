package com.example.server.config;

import com.example.pojo.enums.Language;
import com.example.pojo.vo.SubmissionVO;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class RedisSerializationCompatibilityTests {
    private final RedisConfig config = new RedisConfig();

    @Test
    void cachedValuesFromThePreviousFrameworkKeepTheirTypesAndDates() {
        byte[] cached = """
                ["com.example.pojo.vo.SubmissionVO",{"submissionId":42,"language":"CPP17",
                 "createdAt":[2026,10,20,12,34,56]}]
                """.getBytes(StandardCharsets.UTF_8);
        var serializer = config.redisTemplate(mock(RedisConnectionFactory.class)).getValueSerializer();

        Object decoded = serializer.deserialize(cached);

        assertThat(decoded).isInstanceOfSatisfying(SubmissionVO.class, submission -> {
            assertThat(submission.getSubmissionId()).isEqualTo(42L);
            assertThat(submission.getLanguage()).isEqualTo(Language.CPP17);
            assertThat(submission.getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 10, 20, 12, 34, 56));
        });
    }

    @Test
    void cachedValuesCannotInstantiateTypesOutsideTheExistingAllowlist() {
        byte[] cached = """
                ["java.io.File","untrusted"]
                """.getBytes(StandardCharsets.UTF_8);
        var serializer = config.redisTemplate(mock(RedisConnectionFactory.class)).getValueSerializer();

        assertThatThrownBy(() -> serializer.deserialize(cached))
                .isInstanceOf(org.springframework.data.redis.serializer.SerializationException.class);
    }
}
