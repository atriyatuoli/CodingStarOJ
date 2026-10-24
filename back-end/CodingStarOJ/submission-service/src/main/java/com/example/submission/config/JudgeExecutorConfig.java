package com.example.submission.config;

import com.example.common.concurrent.BoundedExecutors;

import com.example.common.properties.JudgeProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;

@Configuration
public class JudgeExecutorConfig {
    @Bean(destroyMethod = "shutdown")
    public ExecutorService judgeExecutor(JudgeProperties properties) {
        return BoundedExecutors.fixedBounded(
                Math.max(1, properties.getMaxConcurrentJobs()),
                Math.max(1, properties.getMaxQueuedJobs()),
                "judge-");
    }
}
