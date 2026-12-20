package com.example.judge.gojudge;

import com.example.common.judge.CaseFiles;
import com.example.common.properties.JudgeProperties;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component("go-judgeResources")
@ConditionalOnProperty(name = "judge.engine", havingValue = "go-judge")
public final class GoJudgeExecutionService implements SandboxExecutionService, HealthIndicator {
    private final GoJudgeClient client;
    private final GoJudgeArtifacts artifacts;
    private final JudgeProperties properties;
    private final String javaBin;
    private volatile long checkedAt;

    GoJudgeExecutionService(GoJudgeClient client, GoJudgeArtifacts artifacts, JudgeProperties properties,
                            @Value("${judge.go-judge.java-home}") String javaHome) {
        this.client = client;
        this.artifacts = artifacts;
        this.properties = properties;
        this.javaBin = javaHome + "/bin/";
        if (properties.getMetrics().isNormalizationEnabled()) {
            throw new IllegalStateException("Docker runtime calibration cannot be used with go-judge");
        }
    }

    @Override
    public Health health() {
        try {
            requireReady();
            return Health.up().build();
        } catch (RuntimeException ex) {
            return Health.down().build();
        }
    }

    @Override
    public void requireReady() {
        client.checkConfig();
        // /config is public on go-judge. Check authentication and mounts through an actual sandbox.
        var args = List.of("/bin/sh", "-c", "for tool do test -x \"$tool\" || exit 1; done",
                "probe", "/usr/bin/gcc", "/usr/bin/g++", "/usr/bin/python3",
                javaBin + "java", javaBin + "javac", javaBin + "jar");
        long wall = Duration.ofSeconds(2).toNanos();
        var probe = command(args, "", 1024, wall, wall, 64L << 20);
        if (!GoJudgeResult.parse(client.execute(probe, wall)).status().equals("Accepted")) {
            throw new IllegalStateException("go-judge toolchain unavailable");
        }
        checkedAt = System.nanoTime();
    }

    private void checkBackend() {
        long checked = checkedAt;
        if (checked == 0 || System.nanoTime() - checked >= Duration.ofSeconds(5).toNanos()) requireReady();
    }

    private record Toolchain(String source, String artifact, List<String> compile, List<String> run) {}

    private Toolchain tools(Language language, long memoryMb) {
        return switch (language) {
            case C17 -> new Toolchain("main.c", "main",
                    List.of("/usr/bin/gcc", "-std=c17", "-O2", "-pipe", "-o", "main", "main.c", "-lm"),
                    List.of("./main"));
            case CPP17 -> new Toolchain("main.cpp", "main",
                    List.of("/usr/bin/g++", "-std=c++17", "-O2", "-pipe", "-o", "main", "main.cpp"),
                    List.of("./main"));
            case PYTHON3 -> new Toolchain("main.py", "main.py",
                    List.of("/usr/bin/python3", "-I", "-m", "py_compile", "main.py"),
                    List.of("/usr/bin/python3", "-I", "-B", "main.py"));
            case JAVA21 -> new Toolchain("Main.java", "classes.jar",
                    List.of("/bin/sh", "-c", """
                            "$1/javac" -J-XX:ActiveProcessorCount=1 -J-XX:+UseSerialGC -J-XX:TieredStopAtLevel=1 \
                              -encoding UTF-8 -d classes Main.java || exit $?
                            "$1/jar" -J-XX:ActiveProcessorCount=1 -J-XX:+UseSerialGC -J-XX:TieredStopAtLevel=1 c -C classes . > classes.jar || exit 126
                            """, "compile", javaBin),
                    List.of(javaBin + "java", "-Xms16m", "-Xmx" + Math.max(16, memoryMb) + "m",
                            "-XX:+UseSerialGC", "-XX:-UsePerfData", "-XX:ActiveProcessorCount=1",
                            "-XX:+ExitOnOutOfMemoryError", "-cp", "classes.jar", "Main"));
        };
    }

    private Map<String, Object> command(List<String> args, String input, int maxOutput, long cpu, long wall, long memory) {
        var cmd = new HashMap<String, Object>();
        cmd.put("args", args);
        cmd.put("env", List.of("PATH=/usr/bin:/bin", "LANG=C.UTF-8"));
        cmd.put("files", List.of(Map.of("content", input), Map.of("name", "stdout", "max", maxOutput),
                Map.of("name", "stderr", "max", maxOutput)));
        cmd.put("cpuLimit", cpu);
        cmd.put("clockLimit", wall);
        cmd.put("memoryLimit", memory);
        cmd.put("procLimit", properties.getDocker().getMaxProcesses());
        return cmd;
    }

    @Override
    public Compilation compile(String owner, Language language, String sourceCode) {
        return compile((ExecutionCall) null, language, sourceCode);
    }

    @Override
    public Compilation compile(ExecutionCall call, Language language, String sourceCode) {
        checkBackend();
        var tools = tools(language, 0);
        long limit = Duration.ofMillis(properties.getCompileTimeoutMs()).toNanos();
        int maxBytes = properties.getDocker().getMaxArtifactBytes();
        var cmd = command(tools.compile(), "", properties.getMaxOutputBytes(), limit, limit,
                properties.getDocker().getCompileMemoryMb() << 20);
        cmd.put("copyIn", Map.of(tools.source(), Map.of("content", sourceCode)));
        cmd.put("copyOutCached", List.of(tools.artifact() + "?"));
        cmd.put("copyOutMax", maxBytes);
        JsonNode response = client.execute(cmd, limit);
        JsonNode file = response.path("fileIds").path(tools.artifact());
        String id = file.isMissingNode() ? null : GoJudgeClient.fileId(file);
        GoJudgeArtifacts.Key keep = null;
        try {
            var result = GoJudgeResult.parse(response);
            String diagnostics = (result.stdout() + "\n" + result.stderr()).strip();
            if (result.exit() == 126 || result.exit() == 127) {
                throw new IllegalStateException("Compiler unavailable");
            }
            if (!result.status().equals("Accepted")) {
                return new Compilation(false, null, diagnostics, "Compilation failed: " + result.status());
            }
            if (id == null) throw new IllegalStateException("Missing compiled program");
            byte[] bytes = client.download(id, maxBytes);
            if (bytes.length == 0) throw new IllegalStateException("Empty compiled program");
            var program = new CompiledProgram(language, bytes, CompiledProgram.uploadPathFor(language));
            keep = GoJudgeArtifacts.key(call, program);
            return new Compilation(true, program, diagnostics, "");
        } finally {
            if (id != null) artifacts.recycle(keep, id);
        }
    }

    @Override
    public RunResult run(String owner, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        return run((ExecutionCall) null, program, input, timeLimitMs, memoryLimitMb);
    }

    @Override
    public RunResult run(ExecutionCall call, CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        checkBackend();
        var tools = tools(program.language(), memoryLimitMb);
        var metrics = properties.getMetrics();
        long cpu = Duration.ofMillis(timeLimitMs).toNanos();
        long wall = Math.max((long) Math.ceil(cpu * Math.max(1, metrics.getWallTimeMultiplier())),
                cpu + Duration.ofMillis(Math.max(0, metrics.getWallTimeGraceMs())).toNanos());
        long memory = memoryLimitMb << 20;
        int output = call != null && call.attempt().taskId().startsWith("problem-generator-")
                ? CaseFiles.INPUT : properties.getMaxOutputBytes();
        var cmd = command(tools.run(), input, output, cpu, wall, memory);
        var key = GoJudgeArtifacts.key(call, program);
        String id = artifacts.take(key, program.artifact());
        boolean success = false;
        try {
            cmd.put("copyIn", Map.of(tools.artifact(), Map.of("fileId", id)));
            var result = GoJudgeResult.parse(client.execute(cmd, wall)).toRun(cpu, wall, memory);
            success = true;
            return result;
        } finally {
            artifacts.recycle(success ? key : null, id);
        }
    }
}
