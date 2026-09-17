package com.example.common.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "judge")
public class JudgeProperties {
    private int maxSourceBytes = 65536;
    private int maxOutputBytes = 1048576;
    private int maxConcurrentJobs = 2;
    private int maxQueuedJobs = 100;
    private int maxPendingSubmissionsPerUser = 3;
    private long compileTimeoutMs = 30000;
    private long runTimeoutMs = 3000;
    /**
     * How long a row may sit in QUEUED before the reconciliation sweep fails it closed as
     * SYSTEM_ERROR. Keeps a lost queue hand-off from showing "待判" forever.
     */
    private long queuedTimeoutMs = 300000;
    private String corsAllowedOrigin = "http://localhost:5173";
    private Metrics metrics = new Metrics();
    private Docker docker = new Docker();

    public int getMaxSourceBytes() { return maxSourceBytes; }
    public void setMaxSourceBytes(int maxSourceBytes) { this.maxSourceBytes = maxSourceBytes; }
    public int getMaxOutputBytes() { return maxOutputBytes; }
    public void setMaxOutputBytes(int maxOutputBytes) { this.maxOutputBytes = maxOutputBytes; }
    public int getMaxConcurrentJobs() { return maxConcurrentJobs; }
    public void setMaxConcurrentJobs(int maxConcurrentJobs) { this.maxConcurrentJobs = maxConcurrentJobs; }
    public int getMaxQueuedJobs() { return maxQueuedJobs; }
    public void setMaxQueuedJobs(int maxQueuedJobs) { this.maxQueuedJobs = maxQueuedJobs; }
    public int getMaxPendingSubmissionsPerUser() { return maxPendingSubmissionsPerUser; }
    public void setMaxPendingSubmissionsPerUser(int maxPendingSubmissionsPerUser) { this.maxPendingSubmissionsPerUser = maxPendingSubmissionsPerUser; }
    public long getCompileTimeoutMs() { return compileTimeoutMs; }
    public void setCompileTimeoutMs(long compileTimeoutMs) { this.compileTimeoutMs = compileTimeoutMs; }
    public long getRunTimeoutMs() { return runTimeoutMs; }
    public void setRunTimeoutMs(long runTimeoutMs) { this.runTimeoutMs = runTimeoutMs; }
    public long getQueuedTimeoutMs() { return queuedTimeoutMs; }
    public void setQueuedTimeoutMs(long queuedTimeoutMs) { this.queuedTimeoutMs = queuedTimeoutMs; }
    public String getCorsAllowedOrigin() { return corsAllowedOrigin; }
    public String[] getCorsAllowedOrigins() {
        if (corsAllowedOrigin == null || corsAllowedOrigin.isBlank()) {
            return new String[0];
        }
        return java.util.Arrays.stream(corsAllowedOrigin.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .distinct()
                .toArray(String[]::new);
    }
    public void setCorsAllowedOrigin(String corsAllowedOrigin) { this.corsAllowedOrigin = corsAllowedOrigin; }
    public Metrics getMetrics() { return metrics; }
    public void setMetrics(Metrics metrics) { this.metrics = metrics; }
    public Docker getDocker() { return docker; }
    public void setDocker(Docker docker) { this.docker = docker; }

    /**
     * Controls the distinction between raw sandbox usage and the resource usage shown to users.
     * A small calibration program is measured on the same Docker host/image and its fixed language
     * runtime cost is subtracted from CPU/RSS display metrics. Raw limits and wall-clock guards stay
     * in force, so normalization cannot make sleeping or runaway processes escape the sandbox.
     */
    public static class Metrics {
        private boolean normalizationEnabled = true;
        private int calibrationRuns = 3;
        private long calibrationTimeoutMs = 3000;
        private double wallTimeMultiplier = 1.25;
        private long wallTimeGraceMs = 100;
        private long memorySafetyMarginMb = 16;
        private String version = "runtime-baseline-v1";

        public boolean isNormalizationEnabled() { return normalizationEnabled; }
        public void setNormalizationEnabled(boolean normalizationEnabled) { this.normalizationEnabled = normalizationEnabled; }
        public int getCalibrationRuns() { return calibrationRuns; }
        public void setCalibrationRuns(int calibrationRuns) { this.calibrationRuns = calibrationRuns; }
        public long getCalibrationTimeoutMs() { return calibrationTimeoutMs; }
        public void setCalibrationTimeoutMs(long calibrationTimeoutMs) { this.calibrationTimeoutMs = calibrationTimeoutMs; }
        public double getWallTimeMultiplier() { return wallTimeMultiplier; }
        public void setWallTimeMultiplier(double wallTimeMultiplier) { this.wallTimeMultiplier = wallTimeMultiplier; }
        public long getWallTimeGraceMs() { return wallTimeGraceMs; }
        public void setWallTimeGraceMs(long wallTimeGraceMs) { this.wallTimeGraceMs = wallTimeGraceMs; }
        public long getMemorySafetyMarginMb() { return memorySafetyMarginMb; }
        public void setMemorySafetyMarginMb(long memorySafetyMarginMb) { this.memorySafetyMarginMb = memorySafetyMarginMb; }
        public String getVersion() { return version; }
        public void setVersion(String version) { this.version = version; }
    }

    public static class Docker {
        private String host = "";
        private String image = "codingstaroj/judge-runner:java21-cpp17";
        private long connectTimeoutMs = 5000;
        private long commandTimeoutMs = 30000;
        private long timeoutGraceMs = 2000;
        private boolean allowInsecure;
        private int maxProcesses = 64;
        private double cpus = 1.0;
        private long compileMemoryMb = 1024;
        private long nativeRuntimeOverheadMb = 32;
        private long javaRuntimeOverheadMb = 128;
        private int workspaceTmpfsMb = 256;
        private int maxArtifactBytes = 64 * 1024 * 1024;
        private String javaHome = "/opt/java/openjdk";

        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public String getImage() { return image; }
        public void setImage(String image) { this.image = image; }
        public long getConnectTimeoutMs() { return connectTimeoutMs; }
        public void setConnectTimeoutMs(long connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }
        public long getCommandTimeoutMs() { return commandTimeoutMs; }
        public void setCommandTimeoutMs(long commandTimeoutMs) { this.commandTimeoutMs = commandTimeoutMs; }
        public long getTimeoutGraceMs() { return timeoutGraceMs; }
        public void setTimeoutGraceMs(long timeoutGraceMs) { this.timeoutGraceMs = timeoutGraceMs; }
        public boolean isAllowInsecure() { return allowInsecure; }
        public void setAllowInsecure(boolean allowInsecure) { this.allowInsecure = allowInsecure; }
        public int getMaxProcesses() { return maxProcesses; }
        public void setMaxProcesses(int maxProcesses) { this.maxProcesses = maxProcesses; }
        public double getCpus() { return cpus; }
        public void setCpus(double cpus) { this.cpus = cpus; }
        public long getCompileMemoryMb() { return compileMemoryMb; }
        public void setCompileMemoryMb(long compileMemoryMb) { this.compileMemoryMb = compileMemoryMb; }
        public long getNativeRuntimeOverheadMb() { return nativeRuntimeOverheadMb; }
        public void setNativeRuntimeOverheadMb(long nativeRuntimeOverheadMb) { this.nativeRuntimeOverheadMb = nativeRuntimeOverheadMb; }
        public long getJavaRuntimeOverheadMb() { return javaRuntimeOverheadMb; }
        public void setJavaRuntimeOverheadMb(long javaRuntimeOverheadMb) { this.javaRuntimeOverheadMb = javaRuntimeOverheadMb; }
        public int getWorkspaceTmpfsMb() { return workspaceTmpfsMb; }
        public void setWorkspaceTmpfsMb(int workspaceTmpfsMb) { this.workspaceTmpfsMb = workspaceTmpfsMb; }
        public int getMaxArtifactBytes() { return maxArtifactBytes; }
        public void setMaxArtifactBytes(int maxArtifactBytes) { this.maxArtifactBytes = maxArtifactBytes; }
        public String getJavaHome() { return javaHome; }
        public void setJavaHome(String javaHome) { this.javaHome = javaHome; }
    }
}

