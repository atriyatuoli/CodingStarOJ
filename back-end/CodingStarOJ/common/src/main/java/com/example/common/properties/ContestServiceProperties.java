package com.example.common.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "contest-service")
public class ContestServiceProperties {
    private String callerId = "oj-core";
    /** The contest owner stays local; other owners enable its authenticated HTTP adapter. */
    private boolean httpEnabled;
    private boolean discoveryEnabled;
    private String serviceId = "oj-contest";
    private String baseUrl = "http://127.0.0.1:8082";
    private String token = "";
    private int timeoutMs = 3000;
}
