package com.example.problem.ai.task;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

@Data
@Component
@Validated
@ConfigurationProperties("ai.dispatch")
public class AiTaskProperties {
    private boolean publisherEnabled = true;
    private boolean consumerEnabled = true;
    private boolean workerEnabled = true;
    @Min(100) @Max(60000) private long pollMs = 1000;
    @Min(1000) @Max(3600000) private long leaseMs = 30000;
    @Min(100) @Max(60000) private long renewMs = 5000;
    @Min(1) @Max(20) private int maxAttempts = 5;
    @Min(100) @Max(60000) private long retryMs = 10000;
    @Min(100) @Max(10000) private long confirmTimeoutMs = 3000;
    @Min(10000) @Max(300000) private long publishLeaseMs = 30000;
    @Min(1) @Max(100) private int batchSize = 20;
    @Min(1) @Max(100000) private int queueMaxLength = 10000;
    @Min(1000) @Max(7200000) private long totalBudgetMs = 1800000;
    @Min(100) @Max(7200000) private long repairBudgetMs = 300000;
    @Min(0) @Max(10) private int maxManualRetries = 3;
    @Min(0) @Max(2) private int maxRepairCalls = 1;
    @Min(1) @Max(64) private int maxProblemModelCalls = 64;
    @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") private String exchange = "codingstar.ai.v1";
    @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") private String queue = "codingstar.ai.v1";

    @AssertTrue(message = "AI renewal interval must be less than half the lease")
    public boolean isRenewalIntervalValid() { return renewMs * 2 < leaseMs; }
}
