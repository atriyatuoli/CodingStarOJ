package com.example.coach;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class CoachWorker {
    private final CoachSessions sessions;
    private final CoachSettings settings;

    @Scheduled(fixedDelayString="${coach.poll-ms:1000}")
    void poll() {
        if (settings.isEnabled()) sessions.processOne();
    }

    @Scheduled(fixedDelayString="${coach.cleanup-ms:30000}")
    void cleanup() {
        sessions.maintain();
    }
}
