package com.example.common.properties;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Connection settings for the private execution API, independent of Docker credentials. */
@Data
@ConfigurationProperties(prefix = "judge-service")
public class JudgeServiceProperties {
    private String baseUrl = "http://127.0.0.1:8081";
    private boolean discoveryEnabled;
    private String serviceId = "oj-judge";
    private String protocol = "execution-v2";
    @ToString.Exclude
    private String token = "";
    private long timeoutMs = 180_000;
    private int maxMessageBytes = 96 * 1024 * 1024;
}
