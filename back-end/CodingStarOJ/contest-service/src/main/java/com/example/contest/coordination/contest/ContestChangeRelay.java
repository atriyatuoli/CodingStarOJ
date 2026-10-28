package com.example.contest.coordination.contest;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "contest.operations.relay-enabled", havingValue = "true", matchIfMissing = true)
public class ContestChangeRelay {
    private final ContestChangeCoordinator changes;

    @Scheduled(fixedDelayString = "${contest.operations.poll-ms:1000}", scheduler = "contestOperationScheduler")
    public void resume() { changes.runDue(); }
}
