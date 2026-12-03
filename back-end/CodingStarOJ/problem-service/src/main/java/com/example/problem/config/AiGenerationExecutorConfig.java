package com.example.problem.config;

import com.example.common.properties.AiGenerationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.scheduling.concurrent.ThreadPoolExecutorFactoryBean;

@Configuration
public class AiGenerationExecutorConfig {
    @Bean
    public ThreadPoolExecutorFactoryBean aiGenerationExecutor(AiGenerationProperties properties) {
        var executor = new ThreadPoolExecutorFactoryBean();
        executor.setCorePoolSize(Math.max(1, properties.getMaxConcurrentJobs()));
        executor.setMaxPoolSize(Math.max(1, properties.getMaxConcurrentJobs()));
        executor.setQueueCapacity(Math.max(1, properties.getMaxQueuedJobs()));
        executor.setThreadNamePrefix("ai-generation-");
        executor.setDaemon(true);
        return executor;
    }
}
