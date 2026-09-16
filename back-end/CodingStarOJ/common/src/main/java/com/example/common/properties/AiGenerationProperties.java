package com.example.common.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "ai-generation")
public class AiGenerationProperties {
    private String agentBaseUrl = "http://127.0.0.1:8001";
    // Never provide a committed fallback: a mismatched token must fail closed.
    private String agentToken = "";
    /** The readiness endpoint performs a bounded real provider probe. */
    private int healthTimeoutSeconds = 45;
    private int timeoutSeconds = 750;
    /** Maximum duration of one database worker lease. Must exceed the Agent timeout. */
    private int leaseSeconds = 1200;
    private int maxConcurrentJobs = 1;
    private int maxQueuedJobs = 20;
    private int maxPendingJobsPerUser = 2;
    private int maxCaseCount = 20;
    private int maxInputBytes = 65536;
    private int maxResponseBytes = 1048576;
    private int maxAdditionalRequirementsLength = 1000;
    private boolean scoringEnabled;
    private int historyWaLimit = 10;

    public String getAgentBaseUrl() { return agentBaseUrl; }
    public void setAgentBaseUrl(String agentBaseUrl) { this.agentBaseUrl = agentBaseUrl; }
    public String getAgentToken() { return agentToken; }
    public void setAgentToken(String agentToken) { this.agentToken = agentToken; }
    public int getHealthTimeoutSeconds() { return healthTimeoutSeconds; }
    public void setHealthTimeoutSeconds(int healthTimeoutSeconds) { this.healthTimeoutSeconds = healthTimeoutSeconds; }
    public int getTimeoutSeconds() { return timeoutSeconds; }
    public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
    public int getLeaseSeconds() { return leaseSeconds; }
    public void setLeaseSeconds(int leaseSeconds) { this.leaseSeconds = leaseSeconds; }
    public int getMaxConcurrentJobs() { return maxConcurrentJobs; }
    public void setMaxConcurrentJobs(int maxConcurrentJobs) { this.maxConcurrentJobs = maxConcurrentJobs; }
    public int getMaxQueuedJobs() { return maxQueuedJobs; }
    public void setMaxQueuedJobs(int maxQueuedJobs) { this.maxQueuedJobs = maxQueuedJobs; }
    public int getMaxPendingJobsPerUser() { return maxPendingJobsPerUser; }
    public void setMaxPendingJobsPerUser(int maxPendingJobsPerUser) { this.maxPendingJobsPerUser = maxPendingJobsPerUser; }
    public int getMaxCaseCount() { return maxCaseCount; }
    public void setMaxCaseCount(int maxCaseCount) { this.maxCaseCount = maxCaseCount; }
    public int getMaxInputBytes() { return maxInputBytes; }
    public void setMaxInputBytes(int maxInputBytes) { this.maxInputBytes = maxInputBytes; }
    public int getMaxResponseBytes() { return maxResponseBytes; }
    public void setMaxResponseBytes(int maxResponseBytes) { this.maxResponseBytes = maxResponseBytes; }
    public int getMaxAdditionalRequirementsLength() { return maxAdditionalRequirementsLength; }
    public void setMaxAdditionalRequirementsLength(int maxAdditionalRequirementsLength) { this.maxAdditionalRequirementsLength = maxAdditionalRequirementsLength; }
    public boolean isScoringEnabled() { return scoringEnabled; }
    public void setScoringEnabled(boolean scoringEnabled) { this.scoringEnabled = scoringEnabled; }
    public int getHistoryWaLimit() { return historyWaLimit; }
    public void setHistoryWaLimit(int historyWaLimit) { this.historyWaLimit = historyWaLimit; }
}
