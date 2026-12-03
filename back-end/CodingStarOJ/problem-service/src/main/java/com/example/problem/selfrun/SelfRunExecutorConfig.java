package com.example.problem.selfrun;

import com.example.common.properties.JudgeProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolExecutorFactoryBean;

@Configuration
public class SelfRunExecutorConfig {
    @Bean
    public ThreadPoolExecutorFactoryBean selfRunExecutor(JudgeProperties properties) {
        var executor = new ThreadPoolExecutorFactoryBean();
        int workers = Math.max(1, properties.getMaxConcurrentJobs());
        executor.setCorePoolSize(workers);
        executor.setMaxPoolSize(workers);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("self-run-");
        executor.setDaemon(true);
        return executor;
    }
}
