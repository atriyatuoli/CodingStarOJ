package com.example.common.properties;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties("problem-service")
public class ProblemServiceProperties {
    private boolean httpEnabled;
    /** Catalog consumers may be remote independently of the submission owner's evaluation client. */
    private boolean catalogHttpEnabled;
    private boolean useHttpEnabled;
    private boolean discoveryEnabled;
    private String serviceId = "oj-problem";
    private String baseUrl = "http://127.0.0.1:8085";
    private String callerId = "oj-core";
    @ToString.Exclude private String token = "";
    private int timeoutMs = 15000;
    private int maxMessageBytes = 100 * 1024 * 1024;
}
