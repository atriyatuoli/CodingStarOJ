package com.example.submission.config;

import com.example.common.properties.JudgeProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.scheduling.concurrent.ThreadPoolExecutorFactoryBean;

@Configuration
public class JudgeExecutorConfig {
    @Bean
    public ThreadPoolExecutorFactoryBean judgeExecutor(JudgeProperties properties) {
        var executor = new ThreadPoolExecutorFactoryBean();
        executor.setCorePoolSize(Math.max(1, properties.getMaxConcurrentJobs()));
        executor.setMaxPoolSize(Math.max(1, properties.getMaxConcurrentJobs()));
        executor.setQueueCapacity(Math.max(1, properties.getMaxQueuedJobs()));
        executor.setThreadNamePrefix("judge-");
        executor.setDaemon(true);
        return executor;
    }
}
