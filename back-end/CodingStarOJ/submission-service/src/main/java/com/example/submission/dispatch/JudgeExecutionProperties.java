package com.example.submission.dispatch;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

@Component
@ConfigurationProperties("judge.execution")
@Validated
@Data
public class JudgeExecutionProperties {
    @Min(3000) @Max(300000)
    private long leaseMs = 30000;
    @Min(500) @Max(60000)
    private long renewMs = 5000;
    @Min(0) @Max(10)
    private int maxRetries = 3;
    @Min(1000) @Max(60000)
    private long retryInitialMs = 10000;
    @Min(1000) @Max(600000)
    private long retryMaxMs = 60000;

    @AssertTrue(message = "renew-ms must be less than half lease-ms; retry-max-ms must cover retry-initial-ms")
    public boolean isTimingValid() { return renewMs * 2 < leaseMs && retryMaxMs >= retryInitialMs; }

    public long backoff(int executions) {
        return Math.min(retryMaxMs, retryInitialMs * (1L << Math.min(10, Math.max(0, executions - 1))));
    }
}
