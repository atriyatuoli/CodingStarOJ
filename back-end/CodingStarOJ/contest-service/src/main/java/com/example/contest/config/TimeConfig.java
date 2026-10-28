package com.example.contest.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * The single time source for contest window decisions. Pinned to the deployment zone so
 * {@code LocalDateTime} boundary checks match the timestamps written to MySQL.
 */
@Configuration
public class TimeConfig {
    /** Contest business zone; matches the datasource serverTimezone setting. */
    public static final ZoneId CONTEST_ZONE = ZoneId.of("Asia/Shanghai");

    @Bean
    public Clock contestClock() {
        return Clock.system(CONTEST_ZONE);
    }
}
