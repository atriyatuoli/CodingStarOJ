package com.example.problem.config;

import com.example.problem.config.RedisConfig;

import com.example.pojo.enums.Language;
import com.example.pojo.vo.SubmissionVO;
import com.example.pojo.vo.ProblemAdminSummaryVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.RedisSerializer;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;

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

    @ParameterizedTest
    @ValueSource(ints = {1, 3})
    @SuppressWarnings("unchecked")
    void immutableManagementListsCanBeReadFromTheCacheRepeatedly(int size) {
        var value = new ProblemAdminSummaryVO();
        value.setTitle("Management cache fixture");
        value.setArchived(false);
        List<ProblemAdminSummaryVO> cached = IntStream.range(0, size).mapToObj(index -> value).toList();
        var serializer = (RedisSerializer<Object>) config.redisTemplate(mock(RedisConnectionFactory.class)).getValueSerializer();

        byte[] bytes = serializer.serialize(cached);
        for (int read = 0; read < 2; read++) {
            assertThat(serializer.deserialize(bytes)).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                    .hasSize(size).allSatisfy(item -> assertThat(item).isInstanceOfSatisfying(ProblemAdminSummaryVO.class,
                            problem -> assertThat(problem.getTitle()).isEqualTo("Management cache fixture")));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void cachedProblemDetailsRetainTypedEffectiveLimits() {
        var detail = new com.example.pojo.vo.ProblemDetailVO();
        detail.setLanguageLimits(com.example.pojo.vo.ExecutionLimits.forLanguages(List.of(Language.C17, Language.PYTHON3), 1000, 256));
        var serializer = (RedisSerializer<Object>) config.redisTemplate(mock(RedisConnectionFactory.class)).getValueSerializer();

        assertThat(serializer.deserialize(serializer.serialize(detail)))
                .isInstanceOfSatisfying(com.example.pojo.vo.ProblemDetailVO.class,
                        restored -> assertThat(restored.getLanguageLimits()).isEqualTo(detail.getLanguageLimits()));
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
