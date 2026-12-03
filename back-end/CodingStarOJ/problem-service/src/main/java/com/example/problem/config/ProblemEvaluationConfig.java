package com.example.problem.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Clock;
import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class ProblemEvaluationConfig {
    @Bean
    public Clock problemClock() {
        return Clock.system(ZoneId.of("Asia/Shanghai"));
    }

    @Bean
    public ThreadPoolTaskScheduler problemEvaluationScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("problem-evaluation-");
        return scheduler;
    }
}
