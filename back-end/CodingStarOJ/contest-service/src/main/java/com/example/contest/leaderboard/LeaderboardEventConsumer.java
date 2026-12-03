package com.example.contest.leaderboard;

import com.example.common.properties.LeaderboardProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
public class LeaderboardEventConsumer {
    private static final Logger log=LoggerFactory.getLogger(LeaderboardEventConsumer.class);
    private final RabbitTemplate rabbit;
    private final LeaderboardMessageHandler messages;
    private final LeaderboardProperties properties;
    private long notBefore;

    @Scheduled(fixedDelayString="${leaderboard.poll-ms:500}",scheduler="leaderboardScheduler")
    public void consume() {
        if(!properties.isConsumerEnabled() || System.nanoTime()<notBefore) return;
        try {
            for(int i=0;i<properties.getBatchSize();i++) {
                Boolean received=rabbit.execute(channel -> {
                    var delivery=channel.basicGet(properties.getQueue(),false);
                    if(delivery==null) return false;
                    long tag=delivery.getEnvelope().getDeliveryTag();
                    try { messages.handle(delivery.getBody()); }
                    catch(IllegalArgumentException ex) {
                        channel.basicReject(tag,false);
                        log.warn("Rejected invalid leaderboard delivery; durable owner replay remains available");
                        return true;
                    } catch(RuntimeException ex) {
                        channel.basicNack(tag,false,true);
                        throw ex;
                    }
                    channel.basicAck(tag,false);
                    return true;
                });
                if(!Boolean.TRUE.equals(received)) break;
            }
        } catch(RuntimeException ex) {
            notBefore=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(properties.getRetryMs());
            log.warn("Leaderboard consumption deferred; unacknowledged deliveries remain recoverable");
        }
    }
}
