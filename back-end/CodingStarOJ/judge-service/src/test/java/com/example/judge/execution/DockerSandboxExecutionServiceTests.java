package com.example.judge.execution;

import com.example.common.properties.JudgeProperties;
import com.example.pojo.enums.Language;
import com.example.judge.docker.DockerExecutionClient;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DockerSandboxExecutionServiceTests {
    private static final String MARKER = "__CODINGSTAR_RESULT__";

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,false", "false,true", "false,false"})
    void selfRunWithMissingSupervisorMetricsUsesOnlyContainerTermination(boolean timeout, boolean oom) {
        var properties = properties();
        properties.getMetrics().setNormalizationEnabled(false);
        var docker = mock(DockerExecutionClient.class);
        String incomplete = MARKER + "{\"timedOut\":true,\"outputExceeded\":true}";
        when(docker.execute(any())).thenReturn(new DockerExecutionClient.ContainerResult(
                137, timeout, oom, "", incomplete, null));
        var service = new DockerSandboxExecutionService(docker, properties, JsonMapper.builderWithJackson2Defaults().build());
        var attempt = DockerSandboxExecutionService.ExecutionAttempt.verification("selfrun-abc");
        var call = new DockerSandboxExecutionService.ExecutionCall(attempt, java.util.UUID.randomUUID().toString());
        var program = new DockerSandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work");

        var run = service.run(call, program, "", 1000, 256);
        assertThat(run.trustedMetrics()).isFalse();
        assertThat(run.timedOut()).isEqualTo(timeout);
        assertThat(run.memoryExceeded()).isEqualTo(oom);
        assertThat(run.outputExceeded()).isFalse();
    }

    @Test
    void checksPythonSyntaxAndReturnsOnlyTheSourceFile() {
        var docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result("", metrics(1000, 2000, 1024), new byte[]{1}));
        var service = new DockerSandboxExecutionService(docker, properties(), JsonMapper.builderWithJackson2Defaults().build());
        var compilation = service.compile("python", Language.PYTHON3, "raise ValueError()");

        assertThat(compilation.program().artifactUploadPath()).isEqualTo("/work");
        var spec = ArgumentCaptor.forClass(DockerExecutionClient.ContainerSpec.class);
        verify(docker).execute(spec.capture());
        assertThat(spec.getValue().command()).containsSubsequence("/usr/bin/python3", "-I", "-m", "py_compile", "/work/main.py");
        assertThat(spec.getValue().artifactPath()).isEqualTo("/work/main.py");
    }

    @Test
    void compilesC17WithTheMathLibraryAndReturnsANativeArtifact() {
        var docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result("", metrics(1000, 2000, 1024), new byte[]{1}));
        var service = new DockerSandboxExecutionService(docker, properties(), JsonMapper.builderWithJackson2Defaults().build());

        var compilation = service.compile("submission-c", Language.C17, "int main(void) { return 0; }");

        assertThat(compilation.success()).isTrue();
        assertThat(compilation.program().artifactUploadPath()).isEqualTo("/work");
        var spec = ArgumentCaptor.forClass(DockerExecutionClient.ContainerSpec.class);
        verify(docker).execute(spec.capture());
        assertThat(spec.getValue().command()).containsSubsequence(
                "gcc", "-std=c17", "-O2", "-pipe", "-o", "/work/main", "/work/main.c", "-lm");
        assertThat(spec.getValue().artifactPath()).isEqualTo("/work/main");
    }

    @Test
    void subtractsMeasuredLanguageRuntimeBaselineFromDisplayedMetrics() {
        JudgeProperties properties = properties();
        properties.getMetrics().setCalibrationRuns(1);
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any()))
                // Trusted baseline compilation.
                .thenReturn(result("", metrics(20_000, 50_000, 40_000), new byte[]{1}))
                // No-op Java baseline at the same memory setting.
                .thenReturn(result("", metrics(30_000, 60_000, 50_000), null))
                // Submitted Hello program.
                .thenReturn(result("Hello\n", metrics(35_250, 70_000, 51_200), null));
        DockerSandboxExecutionService service = new DockerSandboxExecutionService(docker, properties, JsonMapper.builderWithJackson2Defaults().build());

        DockerSandboxExecutionService.RunResult run = service.run(
                "submission-1-case-1",
                new DockerSandboxExecutionService.CompiledProgram(Language.JAVA21, new byte[]{9}, "/"),
                "",
                1000,
                256
        );

        assertThat(run.trustedMetrics()).isTrue();
        assertThat(run.timedOut()).isFalse();
        assertThat(run.memoryExceeded()).isFalse();
        assertThat(run.timeUs()).isEqualTo(5_250);
        assertThat(run.timeMs()).isEqualTo(6);
        assertThat(run.memoryKb()).isEqualTo(1_200);
        assertThat(run.cpuTimeUs()).isEqualTo(35_250);
        assertThat(run.wallTimeUs()).isEqualTo(70_000);
        assertThat(run.rawMemoryKb()).isEqualTo(51_200);
        assertThat(run.memoryBaselineKb()).isEqualTo(50_000);
        assertThat(run.metricsVersion()).isEqualTo("runtime-baseline-v1-java21");

        ArgumentCaptor<DockerExecutionClient.ContainerSpec> specs =
                ArgumentCaptor.forClass(DockerExecutionClient.ContainerSpec.class);
        verify(docker, times(3)).execute(specs.capture());
        DockerExecutionClient.ContainerSpec actualRun = specs.getAllValues().get(2);
        assertThat(actualRun.memoryMb()).isEqualTo(384);
        assertThat(actualRun.command()).containsSubsequence("--time-ms", "1310");
        assertThat(actualRun.command()).contains("-Xms16m", "-Xmx256m", "-XX:+UseSerialGC",
                "-XX:ActiveProcessorCount=1");
    }

    @Test
    void calibratesPythonForEachEffectiveMemoryLimitAndPreservesTheFullExecutionTimeout() {
        var docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result("", metrics(1000, 2000, 8192), new byte[]{1}));
        var service = new DockerSandboxExecutionService(docker, properties(), JsonMapper.builderWithJackson2Defaults().build());
        var program = new DockerSandboxExecutionService.CompiledProgram(Language.PYTHON3, new byte[]{1}, "/work");

        for (long memoryMb : List.of(32L, 4096L, 4096L)) {
            var run = service.run("python", program, "", 120_000, memoryMb);
            assertThat(run.metricsVersion()).isEqualTo("runtime-baseline-v1-python3");
            assertThat(run.memoryBaselineKb()).isEqualTo(8192);
        }
        var capture = ArgumentCaptor.forClass(DockerExecutionClient.ContainerSpec.class);
        verify(docker, times(6)).execute(capture.capture());
        var specs = capture.getAllValues();
        assertThat(specs.getFirst().uploads().getFirst().content()).isEqualTo("pass\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var lastRun = specs.getLast();
        assertThat(lastRun.command()).containsSubsequence("--", "/usr/bin/python3", "-I", "-B", "/work/main.py");
        assertThat(lastRun.command()).containsSubsequence("--memory-kb", "0");
        assertThat(lastRun.command()).containsSubsequence("--time-ms", "150002");
        assertThat(lastRun.timeout()).isEqualTo(java.time.Duration.ofMillis(152002));
        assertThat(lastRun.memoryMb()).isEqualTo(4128);
    }

    @Test
    void acceptsLegacyMillisecondSupervisorPayloadAndStillDisplaysCpuTime() {
        JudgeProperties properties = properties();
        properties.getMetrics().setNormalizationEnabled(false);
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result(
                "ok\n",
                "\n" + MARKER + "{\"exitCode\":0,\"signal\":0,\"timedOut\":false,"
                        + "\"outputExceeded\":false,\"cpuMs\":12,\"wallMs\":34,\"maxRssKb\":2048}\n",
                null
        ));
        DockerSandboxExecutionService service = new DockerSandboxExecutionService(docker, properties, JsonMapper.builderWithJackson2Defaults().build());

        DockerSandboxExecutionService.RunResult run = service.run(
                "legacy",
                new DockerSandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work"),
                "",
                100,
                256
        );

        assertThat(run.trustedMetrics()).isTrue();
        assertThat(run.timeUs()).isEqualTo(12_000);
        assertThat(run.timeMs()).isEqualTo(12);
        assertThat(run.cpuTimeUs()).isEqualTo(12_000);
        assertThat(run.wallTimeUs()).isEqualTo(34_000);
        assertThat(run.memoryKb()).isEqualTo(2048);
        assertThat(run.metricsVersion()).isEqualTo("rusage-v2");
        verify(docker, times(1)).execute(any());
    }

    @ParameterizedTest
    @EnumSource(value = Language.class, names = {"C17", "CPP17", "PYTHON3"})
    void wallGuardStillRejectsSleepingProgramAfterCpuNormalization(Language language) {
        JudgeProperties properties = properties();
        properties.getMetrics().setCalibrationRuns(1);
        properties.getMetrics().setWallTimeMultiplier(1.0);
        properties.getMetrics().setWallTimeGraceMs(10);
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any()))
                .thenReturn(result("", metrics(10_000, 40_000, 2_000), new byte[]{1}))
                .thenReturn(result("", metrics(10_000, 40_000, 2_000), null))
                .thenReturn(result("", metrics(11_000, 170_000, 2_100), null));
        DockerSandboxExecutionService service = new DockerSandboxExecutionService(docker, properties, JsonMapper.builderWithJackson2Defaults().build());

        DockerSandboxExecutionService.RunResult run = service.run(
                "sleeping",
                new DockerSandboxExecutionService.CompiledProgram(language, new byte[]{1}, "/work"),
                "",
                100,
                64
        );

        assertThat(run.metricsVersion()).isEqualTo("runtime-baseline-v1-" + language.name().toLowerCase(java.util.Locale.ROOT));
        assertThat(run.timeUs()).isEqualTo(1_000);
        assertThat(run.timedOut()).isTrue();
    }

    @Test
    void normalizedMemoryOverProblemLimitIsStillMle() {
        JudgeProperties properties = properties();
        properties.getMetrics().setCalibrationRuns(1);
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any()))
                .thenReturn(result("", metrics(1_000, 2_000, 10_000), new byte[]{1}))
                .thenReturn(result("", metrics(1_000, 2_000, 10_000), null))
                .thenReturn(result("", metrics(2_000, 3_000, 30_000), null));
        DockerSandboxExecutionService service = new DockerSandboxExecutionService(docker, properties, JsonMapper.builderWithJackson2Defaults().build());

        DockerSandboxExecutionService.RunResult run = service.run(
                "memory-heavy",
                new DockerSandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work"),
                "",
                1000,
                16
        );

        assertThat(run.memoryKb()).isEqualTo(20_000);
        assertThat(run.memoryExceeded()).isTrue();
    }

    @Test
    void missingCpuMetricFailsClosedInsteadOfShowingFakeZero() {
        JudgeProperties properties = properties();
        properties.getMetrics().setNormalizationEnabled(false);
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result(
                "",
                "\n" + MARKER + "{\"exitCode\":0,\"signal\":0,\"timedOut\":false,"
                        + "\"outputExceeded\":false,\"wallUs\":1000,\"maxRssKb\":1024}\n",
                null
        ));
        DockerSandboxExecutionService service = new DockerSandboxExecutionService(docker, properties, JsonMapper.builderWithJackson2Defaults().build());

        DockerSandboxExecutionService.RunResult run = service.run(
                "bad-metrics",
                new DockerSandboxExecutionService.CompiledProgram(Language.CPP17, new byte[]{1}, "/work"),
                "",
                1000,
                64
        );

        assertThat(run.trustedMetrics()).isFalse();
        assertThat(run.timeUs()).isEqualTo(-1);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void missingCompiledArtifactIsAnInfrastructureFailure(byte[] artifact) {
        JudgeProperties properties = properties();
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result(
                "",
                metrics(1_000, 2_000, 1_024),
                artifact
        ));
        DockerSandboxExecutionService service = new DockerSandboxExecutionService(docker, properties, JsonMapper.builderWithJackson2Defaults().build());

        assertThatThrownBy(() -> service.compile("missing-artifact", Language.CPP17, "int main() {}"))
                .isInstanceOf(IllegalStateException.class).hasMessage("Compiled artifact unavailable");
    }

    @Test
    void missingCompilerMetricsIsAnInfrastructureFailure() {
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result("", "untrusted transport output", null));
        var service = new DockerSandboxExecutionService(docker, properties(), JsonMapper.builderWithJackson2Defaults().build());
        assertThatThrownBy(() -> service.compile("missing-metrics", Language.CPP17, "int main() {}"))
                .isInstanceOf(IllegalStateException.class).hasMessage("Compiler metrics unavailable");
    }

    @ParameterizedTest
    @EnumSource(value = Language.class, names = {"C17", "CPP17", "PYTHON3"})
    void aCompilerErrorWithTrustedMetricsRemainsANormalCompilationResult(Language language) {
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result("", metrics(1000, 2000, 1024).replace("\"exitCode\":0", "\"exitCode\":1"), null));
        var service = new DockerSandboxExecutionService(docker, properties(), JsonMapper.builderWithJackson2Defaults().build());
        var compilation = service.compile("syntax-error", language, "invalid source");
        assertThat(compilation.success()).isFalse();
        assertThat(compilation.program()).isNull();
        assertThat(compilation.message()).isEqualTo("Compiler exited with code 1");
    }

    @Test
    void reportsSupervisorCompilationTimeout() {
        JudgeProperties properties = properties();
        DockerExecutionClient docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(new DockerExecutionClient.ContainerResult(
                0,
                false,
                false,
                "",
                "\n" + MARKER + "{\"exitCode\":137,\"signal\":9,\"timedOut\":true,"
                        + "\"outputExceeded\":false,\"cpuUs\":1000,\"wallUs\":10000000,"
                        + "\"maxRssKb\":1024}\n",
                null
        ));
        DockerSandboxExecutionService service = new DockerSandboxExecutionService(docker, properties, JsonMapper.builderWithJackson2Defaults().build());

        DockerSandboxExecutionService.Compilation compilation = service.compile(
                "compile-timeout",
                Language.CPP17,
                "int main() {}"
        );

        assertThat(compilation.success()).isFalse();
        assertThat(compilation.message()).isEqualTo("Compilation timed out");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "754,150000,32768,false,false",
            "100001,150000,32768,true,false",
            "754,200001,32768,true,false",
            "754,150000,32769,false,true"
    })
    void defaultUsesOneRunAndEnforcesProblemLimits(long cpu, long wall, long rss, boolean tle, boolean mle) {
        var docker = mock(DockerExecutionClient.class);
        when(docker.execute(any())).thenReturn(result("", metrics(cpu, wall, rss), null));
        var service = new DockerSandboxExecutionService(docker, new JudgeProperties(),
                JsonMapper.builderWithJackson2Defaults().build());
        var run = service.run("raw", new DockerSandboxExecutionService.CompiledProgram(
                Language.PYTHON3, new byte[]{1}, "/work"), "", 100, 32);
        verify(docker, times(1)).execute(any());
        assertThat(run.timeUs()).isEqualTo(cpu);
        assertThat(run.memoryKb()).isEqualTo(rss);
        assertThat(run.memoryBaselineKb()).isZero();
        assertThat(run.metricsVersion()).isEqualTo("rusage-v2");
        assertThat(run.timedOut()).isEqualTo(tle);
        assertThat(run.memoryExceeded()).isEqualTo(mle);
    }

    private JudgeProperties properties() {
        JudgeProperties properties = new JudgeProperties();
        properties.getMetrics().setNormalizationEnabled(true);
        properties.getDocker().setHost("http://127.0.0.1:2375");
        properties.getDocker().setAllowInsecure(true);
        properties.getMetrics().setCalibrationRuns(1);
        properties.getMetrics().setWallTimeGraceMs(60);
        return properties;
    }

    private DockerExecutionClient.ContainerResult result(String stdout, String stderr, byte[] artifact) {
        return new DockerExecutionClient.ContainerResult(0, false, false, stdout, stderr, artifact);
    }

    private String metrics(long cpuUs, long wallUs, long memoryKb) {
        return "\n" + MARKER + "{\"metricsVersion\":\"rusage-v2\",\"exitCode\":0,"
                + "\"signal\":0,\"timedOut\":false,\"outputExceeded\":false,"
                + "\"cpuUs\":" + cpuUs + ",\"wallUs\":" + wallUs
                + ",\"maxRssKb\":" + memoryKb + "}\n";
    }
}
