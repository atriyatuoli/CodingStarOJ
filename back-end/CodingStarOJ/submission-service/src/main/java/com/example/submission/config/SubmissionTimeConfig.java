package com.example.submission.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Clock;
import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
public class SubmissionTimeConfig {
    @Bean Clock submissionClock() { return Clock.system(ZoneId.of("Asia/Shanghai")); }
}
