package com.example.common.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "user-service")
public class UserServiceProperties {
    private String callerId = "oj-core";
    private boolean discoveryEnabled;
    private String serviceId = "oj-user";
    private String baseUrl = "http://127.0.0.1:8084";
    private String token = "";
    private int timeoutMs = 3000;
}
