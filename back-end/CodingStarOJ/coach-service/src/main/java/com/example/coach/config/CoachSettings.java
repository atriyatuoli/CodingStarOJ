package com.example.coach.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties("coach")
public class CoachSettings {
    private boolean enabled;
    private String providerDisclosure;
    private int maxConcurrent = 1;
    private int dailyUserLimit = 24;
    private int dailyTotalLimit = 500;
    private int sessionLimit = 16;
    private String token;
    private String agentToken;
    private boolean discoveryEnabled;
    private boolean agentDiscoveryEnabled;
    private java.util.Set<Long> pilotUserIds = java.util.Set.of();
    private String assignmentUrl = "http://127.0.0.1:8088";
    private String submissionUrl = "http://127.0.0.1:8083";
    private String problemUrl = "http://127.0.0.1:8085";
    private String agentUrl = "http://127.0.0.1:8001";
    private String agentServiceId = "oj-agent";
}
