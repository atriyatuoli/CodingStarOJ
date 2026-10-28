package com.example.problem.ai.task;

import org.springframework.amqp.core.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableScheduling
public class AiTaskConfig {
    @Bean public DirectExchange aiTaskExchange(AiTaskProperties properties) {
        return new DirectExchange(properties.getExchange(), true, false);
    }
    @Bean public Queue aiTaskQueue(AiTaskProperties properties) {
        return QueueBuilder.durable(properties.getQueue()).maxLength(properties.getQueueMaxLength())
                .maxLengthBytes(16 * 1024 * 1024).overflow(QueueBuilder.Overflow.rejectPublish).build();
    }
    @Bean public Binding aiTaskBinding(Queue aiTaskQueue, DirectExchange aiTaskExchange) {
        return BindingBuilder.bind(aiTaskQueue).to(aiTaskExchange).with("ai");
    }
    @Bean public ThreadPoolTaskScheduler aiDispatchScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("ai-dispatch-");
        return scheduler;
    }
    @Bean public ThreadPoolTaskScheduler aiLeaseScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ai-lease-");
        return scheduler;
    }
}
