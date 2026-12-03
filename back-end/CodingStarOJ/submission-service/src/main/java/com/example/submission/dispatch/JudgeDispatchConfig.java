package com.example.submission.dispatch;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableScheduling
public class JudgeDispatchConfig {
    @Bean
    public DirectExchange leaderboardExchange(com.example.common.properties.LeaderboardProperties properties) {
        return new DirectExchange(properties.getExchange(),true,false);
    }
    @Bean
    public DirectExchange judgeDispatchExchange(JudgeDispatchProperties properties) {
        return new DirectExchange(properties.getExchange(), true, false);
    }

    @Bean
    public Queue judgeDispatchQueue(JudgeDispatchProperties properties) {
        return QueueBuilder.durable(properties.getQueue())
                .maxLength(properties.getQueueMaxLength()).maxLengthBytes(16 * 1024 * 1024)
                .overflow(QueueBuilder.Overflow.rejectPublish).build();
    }

    @Bean
    public Binding judgeDispatchBinding(Queue judgeDispatchQueue, DirectExchange judgeDispatchExchange) {
        return BindingBuilder.bind(judgeDispatchQueue).to(judgeDispatchExchange).with("judge");
    }

    @Bean
    public ThreadPoolTaskScheduler judgeDispatchScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("judge-dispatch-");
        return scheduler;
    }

    @Bean
    public ThreadPoolTaskScheduler judgeLeaseScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("judge-lease-");
        return scheduler;
    }
}
