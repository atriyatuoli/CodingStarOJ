package com.example.common.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "contest-service")
public class ContestServiceProperties {
    private String callerId = "oj-core";
    /** Core keeps a local provider until extraction; HTTP can be exercised independently now. */
    private boolean httpEnabled;
    private boolean discoveryEnabled;
    private String serviceId = "oj-core";
    private String baseUrl = "http://127.0.0.1:8082";
    private String token = "";
    private int timeoutMs = 3000;
}
