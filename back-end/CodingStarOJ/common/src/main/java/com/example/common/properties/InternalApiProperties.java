package com.example.common.properties;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.HashMap;
import java.util.Map;

@Data
@ConfigurationProperties("service.internal")
public class InternalApiProperties {
    @ToString.Exclude
    private Map<String, String> callerTokens = new HashMap<>();
    @ToString.Exclude
    private String coachToken = "";
    @ToString.Exclude
    private String assignmentToken = "";
}
