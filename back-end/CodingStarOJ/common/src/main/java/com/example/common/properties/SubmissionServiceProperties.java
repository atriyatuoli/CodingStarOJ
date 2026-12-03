package com.example.common.properties;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties("submission-service")
public class SubmissionServiceProperties {
    private boolean httpEnabled;
    private boolean discoveryEnabled;
    private String serviceId = "oj-submission";
    private String baseUrl = "http://127.0.0.1:8083";
    private String callerId = "oj-core";
    @ToString.Exclude private String token = "";
    private int timeoutMs = 3000;
    private long snapshotTtlMs = 60000;
}
