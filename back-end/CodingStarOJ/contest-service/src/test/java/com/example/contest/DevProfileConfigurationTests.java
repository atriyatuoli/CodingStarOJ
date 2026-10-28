package com.example.contest;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DevProfileConfigurationTests {

    @Test
    void exampleAllowsDatabaseAndRedisConnectionOverrides() throws IOException {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("devOverrides", Map.of(
                "MYSQL_HOST", "db.example.test", "MYSQL_PORT", "13307",
                "MYSQL_DATABASE", "test_db", "CONTEST_DB_USERNAME", "test_user",
                "CONTEST_DB_PASSWORD", "test_password", "REDIS_HOST", "cache.example.test",
                "REDIS_PORT", "16379", "REDIS_PASSWORD", "cache_password",
                "REDIS_DATABASE", "2")));
        var sources = new YamlPropertySourceLoader().load("devExample",
                new ClassPathResource("application-dev.yml.example"));
        assertThat(sources).hasSize(1);
        environment.getPropertySources().addLast(sources.get(0));

        assertThat(environment.getProperty("spring.datasource.url"))
                .startsWith("jdbc:mysql://db.example.test:13307/test_db?");
        assertThat(environment.getProperty("spring.datasource.username")).isEqualTo("test_user");
        assertThat(environment.getProperty("spring.datasource.password")).isEqualTo("test_password");
        assertThat(environment.getProperty("spring.data.redis.host")).isEqualTo("cache.example.test");
        assertThat(environment.getProperty("spring.data.redis.port")).isEqualTo("16379");
        assertThat(environment.getProperty("spring.data.redis.password")).isEqualTo("cache_password");
        assertThat(environment.getProperty("spring.data.redis.database")).isEqualTo("2");
    }
}
