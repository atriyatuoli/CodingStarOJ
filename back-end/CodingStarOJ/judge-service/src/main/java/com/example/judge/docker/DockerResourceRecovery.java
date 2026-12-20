package com.example.judge.docker;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Restart-safe reconciliation runs independently of request completion and readiness probes. */
@Component("dockerResources")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "judge.engine", havingValue = "docker", matchIfMissing = true)
@RequiredArgsConstructor
public class DockerResourceRecovery implements HealthIndicator {
    private final DockerExecutionClient docker;

    @Scheduled(fixedDelayString = "${judge.docker.recovery-interval-ms:10000}")
    public void reconcile() {
        docker.recoverExpiredResources();
    }

    @Override
    public Health health() {
        try {
            docker.requireReady();
            return Health.up().build();
        } catch (IllegalStateException ex) {
            return Health.down().build();
        }
    }
}
