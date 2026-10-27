package com.example.submission.dispatch;

import com.example.submission.service.SubmissionEvaluationChanges;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="judge.dispatch.worker-enabled",havingValue="true",matchIfMissing=true)
public class EvaluationChangeRelay {
    private final SubmissionEvaluationChanges changes;

    @Scheduled(fixedDelayString="${judge.dispatch.poll-ms:1000}",scheduler="judgeDispatchScheduler")
    public void recover() { changes.activateDue(); }
}
