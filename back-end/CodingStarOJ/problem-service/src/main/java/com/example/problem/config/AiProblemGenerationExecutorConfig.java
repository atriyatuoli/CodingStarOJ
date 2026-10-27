package com.example.problem.config;

import com.example.common.concurrent.BoundedExecutors;

import com.example.common.properties.AiGenerationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;

@Configuration
public class AiProblemGenerationExecutorConfig {
    @Bean(name = "aiProblemGenerationExecutor", destroyMethod = "shutdown")
    public ExecutorService aiProblemGenerationExecutor(AiGenerationProperties properties) {
        return BoundedExecutors.fixedBounded(
                Math.max(1, Math.min(2, properties.getMaxConcurrentJobs())),
                Math.max(1, Math.min(10, properties.getMaxQueuedJobs())),
                "ai-problem-generation-");
    }
}
