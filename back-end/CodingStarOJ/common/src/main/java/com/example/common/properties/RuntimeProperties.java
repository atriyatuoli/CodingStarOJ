package com.example.common.properties;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.UUID;

@Getter
@Setter
@ConfigurationProperties("runtime")
public class RuntimeProperties {
    private boolean enabled;
    private String token = "";
    private String instanceId = UUID.randomUUID().toString();

    @PostConstruct
    void validate() {
        if (enabled && (token.length() < 24 || !token.chars().allMatch(c -> c >= 33 && c <= 126)
                || !instanceId.matches("[A-Za-z0-9._-]{1,80}"))) {
            throw new IllegalArgumentException("Runtime operations require a private token and a safe instance identity");
        }
    }
}
