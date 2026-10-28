package com.example.contest.leaderboard;

import com.example.pojo.submission.LeaderboardEvents;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/** Versioned message boundary shared by AMQP delivery and authenticated durable replay. */
@Component
@RequiredArgsConstructor
public class LeaderboardMessageHandler {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(LeaderboardMessageHandler.class);
    private final ObjectMapper json;
    private final LeaderboardProjectionStore store;
    private final io.micrometer.core.instrument.MeterRegistry meters;
    @org.springframework.beans.factory.annotation.Value("${spring.application.name:oj-contest}:${server.port:8082}")
    private String instance;

    public void handle(byte[] payload) {
        if(payload==null || payload.length>16384) throw new IllegalArgumentException("Invalid leaderboard message size");
        LeaderboardEvents.Event event;
        try {
            event=json.readerFor(LeaderboardEvents.Event.class).with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                    .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(payload);
        } catch(RuntimeException ex) { throw new IllegalArgumentException("Invalid leaderboard message"); }
        apply(event,null);
    }

    public boolean apply(LeaderboardEvents.Event event,Long expectedGeneration) {
        LeaderboardEvents.validate(event);
        long started=System.nanoTime();
        try {
            String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(event)));
            boolean applied=store.apply(event,hash,expectedGeneration);
            log.info("Leaderboard apply: event={}, contest={}, submission={}, round={}, sequence={}, generation={}, instance={}, applied={}, durationMs={}",
                    event.eventId(),event.contestId(),event.fact().submissionId(),event.fact().evaluationRound(),event.sequence(),expectedGeneration,
                    instance,applied,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            return applied;
        } catch(java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
        finally { meters.timer("codingstar.leaderboard.apply.duration").record(System.nanoTime()-started,java.util.concurrent.TimeUnit.NANOSECONDS); }
    }
}
