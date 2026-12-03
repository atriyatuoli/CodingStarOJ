package com.example.contest.coordination;

import com.example.common.submission.SubmissionCommandsDirectory;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.contest.mapper.ContestRejudgeOutboxMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/** Claims commit before HTTP; uncertain replies retry the same inbox request ID. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="contest.rejudge.relay-enabled",havingValue="true",matchIfMissing=true)
public class ContestRejudgeRelay {
    private static final Logger log=LoggerFactory.getLogger(ContestRejudgeRelay.class);
    private final ContestRejudgeOutboxMapper outbox;
    private final SubmissionCommandsDirectory submissions;
    private final ObjectMapper mapper;
    private final String owner=UUID.randomUUID().toString();

    @Scheduled(fixedDelayString="${contest.rejudge.poll-ms:1000}",scheduler="contestRejudgeScheduler")
    public void publish() {
        for (var row:outbox.due(20)) {
            if (outbox.claim(row.getId(),owner)!=1) continue;
            try {
                var command=mapper.readValue(row.getPayloadJson(),RejudgeTerminalCommand.class);
                var receipt=submissions.rejudgeTerminal(command);
                if (receipt.outcome()==com.example.pojo.submission.RejudgeReceipt.Outcome.PENDING) {
                    outbox.failed(row.getId(),owner,1000);
                } else outbox.complete(row.getId(),owner);
            } catch (Exception error) {
                long delay=Math.min(60000,1000L<<Math.min(row.getAttempts(),6));
                outbox.failed(row.getId(),owner,delay);
                log.warn("Rejudge handoff pending: request={}, reason={}",row.getId(),error.getClass().getSimpleName());
            }
        }
    }
}
