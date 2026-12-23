package com.example.coach.worker;

import com.example.coach.service.CoachChatService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CoachChatWorker {
    private final CoachChatService chat;

    @Scheduled(fixedDelayString="${coach.poll-ms:1000}")
    void process() {
        chat.process();
    }

    @Scheduled(fixedDelayString="${coach.cleanup-ms:30000}")
    void maintain() {
        chat.maintain();
    }
}
