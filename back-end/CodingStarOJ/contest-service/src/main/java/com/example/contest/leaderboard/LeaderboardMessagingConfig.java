package com.example.contest.leaderboard;

import com.example.common.properties.LeaderboardProperties;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods=false)
public class LeaderboardMessagingConfig {
    @Bean public DirectExchange leaderboardExchange(LeaderboardProperties properties) {
        return new DirectExchange(properties.getExchange(),true,false);
    }
    @Bean public Queue leaderboardQueue(LeaderboardProperties properties) {
        return QueueBuilder.durable(properties.getQueue()).maxLength(properties.getQueueMaxLength())
                .maxLengthBytes(16*1024*1024).overflow(QueueBuilder.Overflow.rejectPublish).build();
    }
    @Bean public Binding leaderboardBinding(Queue leaderboardQueue,DirectExchange leaderboardExchange) {
        return BindingBuilder.bind(leaderboardQueue).to(leaderboardExchange).with("leaderboard");
    }
    @Bean public ThreadPoolTaskScheduler leaderboardScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("leaderboard-");
        return scheduler;
    }
}
