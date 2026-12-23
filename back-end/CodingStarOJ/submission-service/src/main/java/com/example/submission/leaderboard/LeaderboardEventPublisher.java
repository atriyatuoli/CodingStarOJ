package com.example.submission.leaderboard;

import com.example.common.properties.LeaderboardProperties;
import com.example.submission.mapper.LeaderboardEventMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Persistent Outbox with leased claims, mandatory routing and publisher confirmation. */
@Component
@RequiredArgsConstructor
public class LeaderboardEventPublisher {
    private static final Logger log=LoggerFactory.getLogger(LeaderboardEventPublisher.class);
    private final LeaderboardEventMapper events;
    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final LeaderboardProperties properties;
    private final io.micrometer.core.instrument.MeterRegistry meters;
    @org.springframework.beans.factory.annotation.Value("${spring.application.name:oj-submission}:${server.port:8083}")
    private String instance;
    private long notBefore;

    @Scheduled(fixedDelayString="${leaderboard.poll-ms:500}",scheduler="judgeDispatchScheduler")
    public void publish() {
        if(!properties.isPublisherEnabled() || System.nanoTime()<notBefore) return;
        try {
            for (var row : events.due(properties.getBatchSize())) {
                var event = row.event();
                String owner = UUID.randomUUID().toString();
                if (events.claim(event.eventId(), owner, properties.getPublishLeaseMs()) != 1) continue;
                boolean confirmed=false;
                long started=System.nanoTime();
                try {
                    var correlation=new CorrelationData(UUID.randomUUID().toString());
                    var message=MessageBuilder.withBody(json.writeValueAsBytes(event)).setContentType("application/json")
                            .setContentEncoding("UTF-8").setDeliveryMode(MessageDeliveryMode.PERSISTENT).setMessageId(event.eventId()).build();
                    rabbit.send(properties.getExchange(),"leaderboard",message,correlation);
                    confirmed=correlation.getFuture().get(properties.getConfirmTimeoutMs(),TimeUnit.MILLISECONDS).isAck()
                            && correlation.getReturned()==null;
                } catch(InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch(Exception ex) {
                    // Do not log connection strings, credentials or message bodies.
                }
                if(confirmed) {
                    events.confirm(event.eventId(), owner);
                } else {
                    events.defer(event.eventId(), owner, properties.getRetryMs());
                    observe(event,owner,started,false);
                    defer();
                    return;
                }
                observe(event,owner,started,true);
            }
        } catch(RuntimeException ex) { defer(); }
    }

    private void defer() {
        notBefore=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(properties.getRetryMs());
        log.warn("Leaderboard publication deferred; committed events remain replayable");
    }

    private void observe(com.example.pojo.submission.LeaderboardEvents.Event event,String owner,long started,boolean confirmed) {
        long elapsed=System.nanoTime()-started;
        meters.timer("codingstar.leaderboard.publish.duration","outcome",confirmed?"confirmed":"deferred").record(elapsed,TimeUnit.NANOSECONDS);
        log.info("Leaderboard publish: event={}, contest={}, submission={}, round={}, sequence={}, claim={}, instance={}, confirmed={}, durationMs={}",
                event.eventId(),event.contestId(),event.fact().submissionId(),event.fact().evaluationRound(),event.sequence(),
                owner,instance,confirmed,TimeUnit.NANOSECONDS.toMillis(elapsed));
    }
}
