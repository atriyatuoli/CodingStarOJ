package com.example.problem.coordination;

import com.example.problem.domain.change.ProblemEvaluationChangeCoordinator;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="problem.evaluation-change.relay-enabled",havingValue="true",matchIfMissing=true)
public class ProblemEvaluationChangeRelay {
    private final ProblemEvaluationChangeCoordinator coordinator;

    @Scheduled(fixedDelayString="${problem.evaluation-change.poll-ms:1000}",scheduler="problemEvaluationScheduler")
    public void recover() { coordinator.runDue(); }
}
