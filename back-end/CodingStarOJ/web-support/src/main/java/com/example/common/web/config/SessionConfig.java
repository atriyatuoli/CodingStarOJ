package com.example.common.web.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.security.jackson.SecurityJacksonModules;
import tools.jackson.databind.json.JsonMapper;

/** Separate from business caches: session JSON contains scalars and framework CSRF state only. */
@Configuration(proxyBeanMethods = false)
public class SessionConfig {
    @Bean
    RedisSerializer<Object> springSessionDefaultRedisSerializer() {
        var mapper = JsonMapper.builder()
                .addModules(SecurityJacksonModules.getModules(SessionConfig.class.getClassLoader()))
                .build();
        return new JacksonJsonRedisSerializer<>(mapper, Object.class);
    }
}
