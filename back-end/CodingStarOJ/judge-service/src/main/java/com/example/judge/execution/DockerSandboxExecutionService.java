package com.example.judge.execution;

import com.example.judge.api.SandboxExecutionService;

import com.example.common.properties.JudgeProperties;
import com.example.pojo.enums.Language;
import com.example.judge.docker.DockerExecutionClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Shared, security-sensitive execution path for submissions, reference solutions and scoring. */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "judge.engine", havingValue = "docker", matchIfMissing = true)
public class DockerSandboxExecutionService implements SandboxExecutionService {
    private static final Logger log = LoggerFactory.getLogger(DockerSandboxExecutionService.class);
    private static final String RESULT_MARKER = "__CODINGSTAR_RESULT__";
    private static final String SUPERVISOR = "/usr/local/bin/codingstar-sandbox";
    private static final String RAW_METRICS_VERSION = "rusage-v2";
    private static final String NATIVE_BASELINE_SOURCE = "int main(void) { return 0; }\n";
    private static final String JAVA_BASELINE_SOURCE = "public class Main { public static void main(String[] args) {} }\n";

    private final DockerExecutionClient docker;
    private final JudgeProperties properties;
    private final ObjectMapper objectMapper;
    private final Map<Language, CompiledProgram> baselinePrograms = new ConcurrentHashMap<>();
    private final Map<BaselineKey, RuntimeBaseline> runtimeBaselines = new ConcurrentHashMap<>();

    public DockerSandboxExecutionService(
            DockerExecutionClient docker,
            JudgeProperties properties,
            ObjectMapper objectMapper
    ) {
        this.docker = docker;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /** Performs the Docker readiness gate without creating a judge container. */
    public void requireReady() {
        docker.requireReady();
    }

    public Compilation compile(String owner, Language language, String sourceCode) {
        return compile(owner, null, language, sourceCode);
    }

    @Override
    public Compilation compile(ExecutionCall call, Language language, String sourceCode) {
        return compile("exec-" + call.executionId(), call, language, sourceCode);
    }

    private Compilation compile(String owner, ExecutionCall call, Language language, String sourceCode) {
        LanguageProfile profile = LanguageProfile.of(language, properties);
        List<DockerExecutionClient.Upload> uploads = List.of(DockerExecutionClient.Upload.file(
                profile.sourcePath(), sourceCode.getBytes(StandardCharsets.UTF_8), 0444));
        DockerExecutionClient.ContainerResult result = docker.execute(new DockerExecutionClient.ContainerSpec(
                owner + "-compile",
                "0:0",
                supervisedCommand(
                        properties.getCompileTimeoutMs(),
                        0,
                        10001,
                        profile.compileCommand(),
                        "/dev/null", properties.getMaxOutputBytes()
                ),
                uploads,
                properties.getDocker().getCompileMemoryMb(),
                Duration.ofMillis(safeAdd(
                        properties.getCompileTimeoutMs(),
                        properties.getDocker().getTimeoutGraceMs()
                )),
                maxLogBytes(),
                profile.artifactPath(),
                call
        ));
        SupervisorResult supervisor = parse(result);
        if (!result.externallyTimedOut() && !result.oomKilled() && !supervisor.trusted()) {
            throw new IllegalStateException("Compiler metrics unavailable");
        }
        String diagnostics = joinedOutput(result.stdout(), supervisor.stderr());
        boolean success = !result.externallyTimedOut() && !result.oomKilled()
                && supervisor.trusted() && !supervisor.timedOut() && supervisor.exitCode() == 0;
        if (success && (result.artifact() == null || result.artifact().length == 0)) {
            throw new IllegalStateException("Compiled artifact unavailable");
        }
        CompiledProgram program = success
                ? new CompiledProgram(language, result.artifact(), CompiledProgram.uploadPathFor(language))
                : null;
        String message = success ? "" : compilationFailureMessage(result, supervisor);
        if (!success) {
            log.warn("Sandbox compilation failed for {} ({}): {}", owner, language, message);
        }
        return new Compilation(success, program, diagnostics, message);
    }

    /**
     * Report wait4 CPU and peak RSS directly unless legacy calibration is enabled.
     */
    public RunResult run(
            String owner,
            CompiledProgram program,
            String input,
            long timeLimitMs,
            long memoryLimitMb
    ) {
        return run(owner, null, program, input, timeLimitMs, memoryLimitMb);
    }

    @Override
    public RunResult run(ExecutionCall call, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        return run("exec-" + call.executionId(), call, program, input, timeLimitMs, memoryLimitMb);
    }

    private RunResult run(String owner, ExecutionCall call, CompiledProgram program, String input,
                          long timeLimitMs, long memoryLimitMb) {
        LanguageProfile profile = LanguageProfile.of(program.language(), properties);
        RuntimeBaseline baseline = runtimeBaseline(program.language(), memoryLimitMb);
        long limitUs = millisecondsToMicroseconds(Math.max(1, timeLimitMs));
        long allowedUserWallUs = allowedUserWallUs(timeLimitMs);
        long supervisorLimitMs = microsecondsToCeilingMilliseconds(
                safeAdd(baseline.wallTimeUs(), allowedUserWallUs));

        long baselineMemoryMb = kilobytesToCeilingMegabytes(baseline.memoryKb());
        long runtimeAllowanceMb = Math.max(
                profile.runtimeOverheadMb(),
                safeAdd(baselineMemoryMb, Math.max(0, properties.getMetrics().getMemorySafetyMarginMb()))
        );
        long effectiveMemoryMb = safeAdd(Math.max(1, memoryLimitMb), runtimeAllowanceMb);
        RawRun raw = runRaw(
                owner,
                call,
                program,
                input,
                supervisorLimitMs,
                memoryLimitMb,
                effectiveMemoryMb
        );

        if (!raw.trustedMetrics() && call != null && call.attempt().taskId().startsWith(SELF_RUN_TASK_PREFIX)) {
            return new RunResult(raw.externallyTimedOut(), raw.oomKilled(), false, raw.exitCode(), 0,
                    -1, -1, raw.stdout(), raw.stderr(), false, -1, -1, -1, -1, -1, CONTAINER_LIMIT_METRICS);
        }

        long reportedCpuUs = baseline.calibrated()
                ? Math.max(0, raw.cpuTimeUs() - baseline.cpuTimeUs())
                : raw.cpuTimeUs();
        long reportedWallUs = baseline.calibrated()
                ? Math.max(0, raw.wallTimeUs() - baseline.wallTimeUs())
                : raw.wallTimeUs();
        long reportedMemoryKb = baseline.calibrated()
                ? Math.max(0, raw.rawMemoryKb() - baseline.memoryKb())
                : raw.rawMemoryKb();

        boolean cpuLimitExceeded = raw.trustedMetrics() && reportedCpuUs > limitUs;
        boolean wallLimitExceeded = raw.trustedMetrics() && reportedWallUs > allowedUserWallUs;
        boolean rawMemoryExceeded = raw.rawMemoryKb() > effectiveMemoryMb * 1024L;
        // The container allowance protects the supervisor. It is not extra contestant memory.
        boolean problemMemoryExceeded = raw.trustedMetrics()
                && reportedMemoryKb > Math.max(1, memoryLimitMb) * 1024L;
        boolean timedOut = raw.externallyTimedOut() || raw.supervisorTimedOut()
                || cpuLimitExceeded || wallLimitExceeded;
        boolean memoryExceeded = raw.oomKilled() || rawMemoryExceeded || problemMemoryExceeded;
        String metricsVersion = baseline.calibrated()
                ? normalizedMetricsVersion(program.language())
                : RAW_METRICS_VERSION;

        return new RunResult(
                timedOut,
                memoryExceeded,
                raw.outputExceeded(),
                raw.exitCode(),
                raw.signal(),
                microsecondsToCeilingMilliseconds(reportedCpuUs),
                reportedMemoryKb,
                raw.stdout(),
                raw.stderr(),
                raw.trustedMetrics(),
                reportedCpuUs,
                raw.cpuTimeUs(),
                raw.wallTimeUs(),
                raw.rawMemoryKb(),
                baseline.calibrated() ? baseline.memoryKb() : 0,
                metricsVersion
        );
    }

    private RawRun runRaw(
            String owner,
            ExecutionCall call,
            CompiledProgram program,
            String input,
            long supervisorTimeLimitMs,
            long problemMemoryLimitMb,
            long effectiveMemoryMb
    ) {
        int outputBytes = call != null && call.attempt().taskId().startsWith("problem-generator-")
                ? com.example.common.judge.CaseFiles.INPUT : properties.getMaxOutputBytes();
        LanguageProfile profile = LanguageProfile.of(program.language(), properties);
        List<DockerExecutionClient.Upload> uploads = List.of(
                DockerExecutionClient.Upload.archive(program.artifactUploadPath(), program.artifact()),
                DockerExecutionClient.Upload.file(
                        "/work/input", input.getBytes(StandardCharsets.UTF_8), 0444)
        );
        DockerExecutionClient.ContainerResult result = docker.execute(new DockerExecutionClient.ContainerSpec(
                owner + "-run",
                "0:0",
                supervisedCommand(
                        supervisorTimeLimitMs,
                        profile.addressSpaceLimitKb(problemMemoryLimitMb),
                        10002,
                        profile.runCommand(problemMemoryLimitMb),
                        "/work/input", outputBytes
                ),
                uploads,
                effectiveMemoryMb,
                Duration.ofMillis(safeAdd(
                        supervisorTimeLimitMs,
                        properties.getDocker().getTimeoutGraceMs()
                )),
                maxLogBytes(outputBytes),
                null,
                call
        ));
        SupervisorResult supervisor = parse(result);
        return new RawRun(
                result.externallyTimedOut(),
                result.oomKilled(),
                supervisor.timedOut(),
                supervisor.outputExceeded(),
                supervisor.trusted() ? supervisor.exitCode() : result.exitCode(),
                supervisor.signal(),
                supervisor.cpuTimeUs(),
                supervisor.wallTimeUs(),
                supervisor.maxRssKb(),
                result.stdout(),
                supervisor.stderr(),
                supervisor.trusted()
        );
    }

    private RuntimeBaseline runtimeBaseline(Language language, long memoryLimitMb) {
        if (!properties.getMetrics().isNormalizationEnabled()) {
            return RuntimeBaseline.unavailable();
        }
        BaselineKey key = new BaselineKey(language, Math.max(16, memoryLimitMb));
        try {
            return runtimeBaselines.computeIfAbsent(key, this::calibrateBaseline);
        } catch (RuntimeException ex) {
            // The actual submission still gets a chance to run with raw metrics. A failed
            // calibration is deliberately not cached, so a later request can recover.
            log.warn("Unable to calibrate {} runtime metrics at {} MB; using raw metrics",
                    language, key.memoryLimitMb(), ex);
            return RuntimeBaseline.unavailable();
        }
    }

    private RuntimeBaseline calibrateBaseline(BaselineKey key) {
        CompiledProgram program = baselinePrograms.computeIfAbsent(key.language(), this::compileBaselineProgram);
        LanguageProfile profile = LanguageProfile.of(key.language(), properties);
        int runs = Math.max(1, Math.min(9, properties.getMetrics().getCalibrationRuns()));
        long calibrationTimeoutMs = Math.max(500, properties.getMetrics().getCalibrationTimeoutMs());
        long calibrationMemoryMb = Math.max(
                512,
                safeAdd(key.memoryLimitMb(), profile.runtimeOverheadMb())
        );
        long[] cpuSamples = new long[runs];
        long[] wallSamples = new long[runs];
        long[] memorySamples = new long[runs];
        for (int i = 0; i < runs; i++) {
            RawRun sample = runRaw(
                    "metrics-baseline-" + key.language().name().toLowerCase() + "-" + i,
                    null,
                    program,
                    "",
                    calibrationTimeoutMs,
                    key.memoryLimitMb(),
                    calibrationMemoryMb
            );
            if (!sample.trustedMetrics() || sample.externallyTimedOut() || sample.supervisorTimedOut()
                    || sample.oomKilled() || sample.outputExceeded() || sample.exitCode() != 0) {
                throw new IllegalStateException("Runtime baseline program did not complete successfully");
            }
            cpuSamples[i] = sample.cpuTimeUs();
            wallSamples[i] = sample.wallTimeUs();
            memorySamples[i] = sample.rawMemoryKb();
        }
        // Use the upper observed baseline. JVM startup varies with host load; subtracting a
        // median from a single short-lived run would leak that variance into every Hello/A+B
        // result. The upper sample is conservative for display normalization and still leaves
        // the raw metric available to teachers.
        RuntimeBaseline baseline = new RuntimeBaseline(
                Arrays.stream(cpuSamples).max().orElse(0),
                Arrays.stream(wallSamples).max().orElse(0),
                Arrays.stream(memorySamples).max().orElse(0),
                true
        );
        log.info("Calibrated {} judge baseline at {} MB: cpu={} us, wall={} us, rss={} KB",
                key.language(), key.memoryLimitMb(), baseline.cpuTimeUs(),
                baseline.wallTimeUs(), baseline.memoryKb());
        return baseline;
    }

    private CompiledProgram compileBaselineProgram(Language language) {
        String source = switch (language) {
            case C17, CPP17 -> NATIVE_BASELINE_SOURCE;
            case JAVA21 -> JAVA_BASELINE_SOURCE;
            case PYTHON3 -> "pass\n";
        };
        Compilation compilation = compile("metrics-baseline-" + language.name().toLowerCase(), language, source);
        if (!compilation.success() || compilation.program() == null) {
            throw new IllegalStateException("Unable to compile runtime baseline: " + compilation.message());
        }
        return compilation.program();
    }

    private long allowedUserWallUs(long timeLimitMs) {
        long limitUs = millisecondsToMicroseconds(Math.max(1, timeLimitMs));
        double multiplier = Math.max(1.0, properties.getMetrics().getWallTimeMultiplier());
        long multiplied = multiplier >= Long.MAX_VALUE / (double) limitUs
                ? Long.MAX_VALUE
                : (long) Math.ceil(limitUs * multiplier);
        long withGrace = safeAdd(
                limitUs,
                millisecondsToMicroseconds(Math.max(0, properties.getMetrics().getWallTimeGraceMs()))
        );
        return Math.max(multiplied, withGrace);
    }

    private List<String> supervisedCommand(
            long timeMs,
            long memoryKb,
            int uid,
            List<String> command,
            String inputPath, int outputBytes
    ) {
        List<String> result = new ArrayList<>(List.of(
                SUPERVISOR,
                "--time-ms", String.valueOf(Math.max(1, timeMs)),
                "--memory-kb", String.valueOf(Math.max(0, memoryKb)),
                "--output-bytes", String.valueOf(outputBytes),
                "--processes", String.valueOf(properties.getDocker().getMaxProcesses()),
                "--uid", String.valueOf(uid),
                "--gid", String.valueOf(uid),
                "--input", inputPath,
                "--"
        ));
        result.addAll(command);
        return result;
    }

    private SupervisorResult parse(DockerExecutionClient.ContainerResult result) {
        String stderr = result.stderr() == null ? "" : result.stderr();
        int marker = stderr.lastIndexOf(RESULT_MARKER);
        if (marker < 0) {
            return SupervisorResult.missing(stderr);
        }
        String payload = stderr.substring(marker + RESULT_MARKER.length()).trim();
        String programStderr = stderr.substring(0, marker).stripTrailing();
        try {
            JsonNode json = objectMapper.readTree(payload);
            long cpuTimeUs = microseconds(json, "cpuUs", "cpuMs");
            long wallTimeUs = microseconds(json, "wallUs", "wallMs");
            long maxRssKb = json.path("maxRssKb").asLong(-1);
            boolean trusted = cpuTimeUs >= 0 && wallTimeUs >= 0 && maxRssKb >= 0;
            return new SupervisorResult(
                    trusted,
                    json.path("exitCode").asInt(-1),
                    json.path("signal").asInt(0),
                    json.path("timedOut").asBoolean(false),
                    json.path("outputExceeded").asBoolean(false),
                    cpuTimeUs,
                    wallTimeUs,
                    maxRssKb,
                    programStderr
            );
        } catch (Exception ex) {
            return SupervisorResult.missing(programStderr);
        }
    }

    private long microseconds(JsonNode json, String microsecondField, String millisecondField) {
        JsonNode microseconds = json.get(microsecondField);
        if (microseconds != null && microseconds.canConvertToLong()) {
            return microseconds.asLong(-1);
        }
        JsonNode milliseconds = json.get(millisecondField);
        if (milliseconds != null && milliseconds.canConvertToLong()) {
            long value = milliseconds.asLong(-1);
            return value < 0 ? -1 : millisecondsToMicroseconds(value);
        }
        return -1;
    }

    private int maxLogBytes() {
        return maxLogBytes(properties.getMaxOutputBytes());
    }

    private int maxLogBytes(int outputBytes) {
        long wanted = outputBytes * 2L + 64 * 1024L;
        return (int) Math.min(Integer.MAX_VALUE - 1L, wanted);
    }

    private String joinedOutput(String stdout, String stderr) {
        String out = stdout == null ? "" : stdout.stripTrailing();
        String err = stderr == null ? "" : stderr.stripTrailing();
        if (out.isBlank()) return err;
        if (err.isBlank()) return out;
        return out + "\n" + err;
    }

    private String compilationFailureMessage(
            DockerExecutionClient.ContainerResult container,
            SupervisorResult supervisor
    ) {
        if (container.externallyTimedOut() || supervisor.timedOut()) return "Compilation timed out";
        if (container.oomKilled()) return "Compilation exceeded its memory limit";
        if (supervisor.outputExceeded()) return "Compiler diagnostics exceeded the output limit";
        if (supervisor.signal() != 0) return "Compiler terminated by signal " + supervisor.signal();
        if (supervisor.exitCode() != 0) return "Compiler exited with code " + supervisor.exitCode();
        return "Compilation failed";
    }

    private String normalizedMetricsVersion(Language language) {
        String configured = properties.getMetrics().getVersion();
        String version = configured == null || configured.isBlank() ? "runtime-baseline-v1" : configured.trim();
        return version + "-" + language.name().toLowerCase();
    }

    private static long millisecondsToMicroseconds(long milliseconds) {
        return milliseconds > Long.MAX_VALUE / 1000L ? Long.MAX_VALUE : milliseconds * 1000L;
    }

    private static long microsecondsToCeilingMilliseconds(long microseconds) {
        if (microseconds <= 0) return 0;
        return 1 + (microseconds - 1) / 1000L;
    }

    private static long kilobytesToCeilingMegabytes(long kilobytes) {
        if (kilobytes <= 0) return 0;
        return 1 + (kilobytes - 1) / 1024L;
    }

    private static long safeAdd(long left, long right) {
        if (right > 0 && left > Long.MAX_VALUE - right) return Long.MAX_VALUE;
        if (right < 0 && left < Long.MIN_VALUE - right) return Long.MIN_VALUE;
        return left + right;
    }

    private record RawRun(
            boolean externallyTimedOut,
            boolean oomKilled,
            boolean supervisorTimedOut,
            boolean outputExceeded,
            int exitCode,
            int signal,
            long cpuTimeUs,
            long wallTimeUs,
            long rawMemoryKb,
            String stdout,
            String stderr,
            boolean trustedMetrics
    ) {
    }

    private record SupervisorResult(
            boolean trusted,
            int exitCode,
            int signal,
            boolean timedOut,
            boolean outputExceeded,
            long cpuTimeUs,
            long wallTimeUs,
            long maxRssKb,
            String stderr
    ) {
        private static SupervisorResult missing(String stderr) {
            return new SupervisorResult(false, -1, 0, false, false, -1, -1, -1, stderr);
        }
    }

    private record RuntimeBaseline(
            long cpuTimeUs,
            long wallTimeUs,
            long memoryKb,
            boolean calibrated
    ) {
        private static RuntimeBaseline unavailable() {
            return new RuntimeBaseline(0, 0, 0, false);
        }
    }

    private record BaselineKey(Language language, long memoryLimitMb) {
    }

    private record LanguageProfile(
            String sourcePath,
            List<String> compileCommand,
            String artifactPath,
            long runtimeOverheadMb,
            java.util.function.LongFunction<List<String>> runCommandFactory,
            boolean addressSpaceLimit
    ) {
        private static LanguageProfile of(Language language, JudgeProperties properties) {
            return switch (language) {
                case CPP17 -> nativeProfile(properties, "/work/main.cpp",
                        List.of("g++", "-std=c++17", "-O2", "-pipe", "-o", "/work/main", "/work/main.cpp"));
                case C17 -> nativeProfile(properties, "/work/main.c",
                        List.of("gcc", "-std=c17", "-O2", "-pipe", "-o", "/work/main", "/work/main.c", "-lm"));
                case PYTHON3 -> new LanguageProfile(
                        "/work/main.py",
                        List.of("/usr/bin/python3", "-I", "-m", "py_compile", "/work/main.py"),
                        "/work/main.py",
                        properties.getDocker().getPythonRuntimeOverheadMb(),
                        ignored -> List.of("/usr/bin/python3", "-I", "-B", "/work/main.py"),
                        false
                );
                case JAVA21 -> new LanguageProfile(
                        "/work/Main.java",
                        List.of(properties.getDocker().getJavaHome() + "/bin/javac",
                                "-J-XX:ActiveProcessorCount=1", "-J-XX:+UseSerialGC", "-J-XX:TieredStopAtLevel=1",
                                "-encoding", "UTF-8", "-d", "/work", "/work/Main.java"),
                        "/work",
                        properties.getDocker().getJavaRuntimeOverheadMb(),
                        memory -> {
                            long heapMb = Math.max(16, memory);
                            long initialHeapMb = Math.min(16, heapMb);
                            return List.of(
                                    properties.getDocker().getJavaHome() + "/bin/java",
                                    "-Xms" + initialHeapMb + "m",
                                    "-Xmx" + heapMb + "m",
                                    "-XX:+UseSerialGC",
                                    "-XX:-UsePerfData",
                                    "-XX:ActiveProcessorCount=1",
                                    "-XX:+ExitOnOutOfMemoryError",
                                    "-cp", "/work", "Main"
                            );
                        },
                        false
                );
            };
        }

        private static LanguageProfile nativeProfile(JudgeProperties properties, String sourcePath, List<String> compiler) {
            return new LanguageProfile(sourcePath, compiler, "/work/main",
                    properties.getDocker().getNativeRuntimeOverheadMb(), ignored -> List.of("/work/main"), true);
        }

        private List<String> runCommand(long memoryMb) {
            return runCommandFactory.apply(memoryMb);
        }

        private long addressSpaceLimitKb(long memoryMb) {
            return addressSpaceLimit ? Math.max(1, memoryMb) * 1024L : 0;
        }
    }
}
