package com.example.problem.config;

import com.example.common.concurrent.BoundedExecutors;

import com.example.common.properties.AiGenerationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;

@Configuration
public class AiGenerationExecutorConfig {
    @Bean(destroyMethod = "shutdown")
    public ExecutorService aiGenerationExecutor(AiGenerationProperties properties) {
        return BoundedExecutors.fixedBounded(
                Math.max(1, properties.getMaxConcurrentJobs()),
                Math.max(1, properties.getMaxQueuedJobs()),
                "ai-generation-");
    }
}
