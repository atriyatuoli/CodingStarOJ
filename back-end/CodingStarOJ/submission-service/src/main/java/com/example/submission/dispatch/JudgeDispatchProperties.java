package com.example.submission.dispatch;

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
@ConfigurationProperties("judge.dispatch")
public class JudgeDispatchProperties {
    @Min(1) @Max(100000)
    private int maxPending = 1000;
    @Min(1) @Max(100)
    private int batchSize = 20;
    @Min(100) @Max(60000)
    private long pollMs = 1000;
    @Min(100) @Max(10000)
    private long confirmTimeoutMs = 3000;
    @Min(10000) @Max(300000)
    private long publishLeaseMs = 30000;
    @Min(1000) @Max(60000)
    private long retryInitialMs = 10000;
    @Min(60000) @Max(600000)
    private long retryMaxMs = 60000;
    private boolean publisherEnabled = true;
    private boolean consumerEnabled = true;
    private boolean workerEnabled = true;
    @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}")
    private String exchange = "codingstar.judge.v1";
    @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}")
    private String queue = "codingstar.judge.v1";
    @Min(1) @Max(100000)
    private int queueMaxLength = 10000;
}
