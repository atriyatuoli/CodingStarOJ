package com.example.common.properties;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Data
@Validated
@ConfigurationProperties("leaderboard")
public class LeaderboardProperties {
    private boolean publisherEnabled = true;
    private boolean consumerEnabled = true;
    @Min(100) @Max(10000) private long pollMs = 500;
    @Min(1) @Max(500) private int batchSize = 100;
    @Min(100) @Max(10000) private long confirmTimeoutMs = 3000;
    @Min(1000) @Max(120000) private long publishLeaseMs = 30000;
    @Min(100) @Max(60000) private long retryMs = 1000;
    @NotBlank private String exchange = "codingstar.leaderboard.v1";
    @NotBlank private String queue = "codingstar.leaderboard.v1";
    @Min(1) @Max(100000) private int queueMaxLength = 10000;
}
