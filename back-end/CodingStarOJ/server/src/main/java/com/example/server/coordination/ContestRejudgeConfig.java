package com.example.server.coordination;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods=false)
@EnableScheduling
public class ContestRejudgeConfig {
    @Bean public ThreadPoolTaskScheduler problemEvaluationScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("problem-evaluation-");
        return scheduler;
    }
    @Bean public ThreadPoolTaskScheduler contestOperationScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("contest-operation-");
        return scheduler;
    }

    @Bean public ThreadPoolTaskScheduler contestRejudgeScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2); scheduler.setThreadNamePrefix("contest-rejudge-");
        return scheduler;
    }
}
