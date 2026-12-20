package com.example.judge.gojudge;

import com.example.judge.api.SandboxExecutionService.CompiledProgram;
import com.example.judge.api.SandboxExecutionService.ExecutionAttempt;
import com.example.judge.api.SandboxExecutionService.ExecutionCall;
import com.example.common.properties.JudgeProperties;
import com.example.pojo.enums.Language;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;

/** Only idle IDs are cached. Removing an entry transfers exclusive ownership to the caller. */
@Component
@ConditionalOnProperty(name = "judge.engine", havingValue = "go-judge")
final class GoJudgeArtifacts {
    record Key(ExecutionAttempt attempt, Language language, String digest) {}
    private record Idle(String id, long created) {}
    private static final long TTL = Duration.ofSeconds(30).toNanos();
    private final ConcurrentHashMap<Key, Idle> idle = new ConcurrentHashMap<>();
    private final GoJudgeClient client;
    private final int capacity;

    GoJudgeArtifacts(GoJudgeClient client, JudgeProperties properties) {
        this.client = client;
        capacity = Math.max(1, properties.getMaxConcurrentJobs());
    }

    static Key key(ExecutionCall call, CompiledProgram program) {
        if (call == null || call.attempt().round() == null) return null;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(program.artifact());
            return new Key(call.attempt(), program.language(), HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    String take(Key key, byte[] bytes) {
        Idle entry = key == null ? null : idle.remove(key);
        if (entry != null) {
            if (System.nanoTime() - entry.created() < TTL) return entry.id();
            client.release(entry.id());
        }
        return client.upload(bytes);
    }

    void recycle(Key key, String id) {
        if (key == null || idle.size() >= capacity
                || idle.putIfAbsent(key, new Idle(id, System.nanoTime())) != null) {
            client.release(id);
        }
    }

    @Scheduled(fixedDelay = 5000)
    void expire() {
        idle.forEach((key, value) -> {
            if (System.nanoTime() - value.created() >= TTL && idle.remove(key, value)) client.release(value.id());
        });
    }

    @PreDestroy
    void close() {
        idle.forEach((key, value) -> {
            if (idle.remove(key, value)) client.release(value.id());
        });
    }
}
