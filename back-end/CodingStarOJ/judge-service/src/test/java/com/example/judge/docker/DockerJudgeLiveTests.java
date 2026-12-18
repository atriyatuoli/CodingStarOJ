package com.example.judge.docker;

import com.example.common.properties.JudgeProperties;
import com.example.pojo.enums.Language;
import com.example.judge.execution.DockerSandboxExecutionService;
import com.example.judge.api.SandboxExecutionService.ExecutionAttempt;
import com.example.judge.api.SandboxExecutionService.ExecutionCall;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in smoke test against a real Docker Engine and the configured judge image. */
@EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_DOCKER_TEST", matches = "true")
class DockerJudgeLiveTests {
    @Test
    @EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_REUSE_TEST", matches = "true")
    void reusesOnlyCleanCasesOfTheSameAttempt() {
        var properties = properties();
        var mapper = JsonMapper.builderWithJackson2Defaults().build();
        var docker = new DockerExecutionClient(properties, mapper);
        var sandbox = new DockerSandboxExecutionService(docker, properties, mapper);
        var compiled = sandbox.compile("reuse", Language.C17, """
                #define _GNU_SOURCE
                #include <stdio.h>
                #include <unistd.h>
                int main(void) {
                    char ns[128] = {0};
                    if (gethostname(ns, sizeof(ns)) != 0) return 1;
                    int mode = getchar();
                    if (access("/tmp/marker", F_OK) == 0) return 2;
                    if (mode == 'd') {
                        FILE *f = fopen("/tmp/marker", "w");
                        if (!f) return 3;
                        fclose(f);
                    }
                    if (mode == 'p' && fork() == 0) { setsid(); sleep(10); _exit(0); }
                    if (mode == 'p') usleep(100000);
                    printf("%c %s", mode, ns);
                    return 0;
                }
                """);
        assertThat(compiled.success()).as(compiled.diagnostics()).isTrue();
        try {
            String previous = "";
            for (String input : java.util.List.of("a", "b", "d", "c", "p", "e", "f")) {
                var attempt = new ExecutionAttempt("reuse", 1L, input.equals("f") ? "other" : "one");
                long start = System.nanoTime();
                var result = sandbox.run(new ExecutionCall(attempt, UUID.randomUUID().toString()),
                        compiled.program(), input, 2000, 128);
                assertThat(result.trustedMetrics()).as(result.stderr()).isTrue();
                assertThat(result.exitCode()).isZero();
                assertThat(result.stdout()).startsWith(input + " ");
                String ns = result.stdout().substring(2);
                assertThat(ns).matches("[a-f0-9]{12}");
                System.out.printf("REUSE input=%s container=%s elapsedMs=%d cpuUs=%d rssKiB=%d%n",
                        input, ns, (System.nanoTime() - start) / 1_000_000, result.cpuTimeUs(), result.memoryKb());
                if ("bdp".contains(input)) assertThat(ns).isEqualTo(previous);
                else assertThat(ns).isNotEqualTo(previous);
                previous = ns;
            }
        } finally {
            docker.closeIdle();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_REUSE_TEST", matches = "true")
    void reusesCompiledProgramsAcrossLanguages() {
        var properties = properties();
        var mapper = JsonMapper.builderWithJackson2Defaults().build();
        var docker = new DockerExecutionClient(properties, mapper);
        var sandbox = new DockerSandboxExecutionService(docker, properties, mapper);
        try {
            for (var language : java.util.List.of(Language.CPP17, Language.JAVA21, Language.PYTHON3)) {
                String source = switch (language) {
                    case CPP17 -> """
                            #include <iostream>
                            #include <unistd.h>
                            int main() { char name[128]{}; gethostname(name, sizeof(name));
                                std::cout << name << " " << char(std::cin.get()); }
                            """;
                    case JAVA21 -> """
                            class Main {
                                public static void main(String[] args) throws Exception {
                                    System.out.print(System.getenv("HOSTNAME") + " " + (char)System.in.read());
                                }
                            }
                            """;
                    case PYTHON3 -> "import os; print(os.environ['HOSTNAME'], input(), end='')";
                    default -> throw new AssertionError();
                };
                var compiled = sandbox.compile("live-reuse", language, source);
                assertThat(compiled.success()).as(compiled.diagnostics()).isTrue();
                var attempt = new ExecutionAttempt("reuse", 1L, language.name());
                String host = null;
                for (String input : java.util.List.of("1", "2", "3")) {
                    long start = System.nanoTime();
                    var result = sandbox.run(new ExecutionCall(attempt, UUID.randomUUID().toString()),
                            compiled.program(), input, 3000, 256);
                    assertThat(result.trustedMetrics()).as(result.stderr()).isTrue();
                    assertThat(result.exitCode()).as(result.stderr()).isZero();
                    System.out.printf("REUSE language=%s input=%s elapsedMs=%d cpuUs=%d rssKiB=%d%n",
                            language, input, (System.nanoTime() - start) / 1_000_000, result.cpuTimeUs(), result.memoryKb());
                    if (host == null) host = result.stdout().split(" ")[0];
                    assertThat(result.stdout()).isEqualTo(host + " " + input);
                }
                docker.closeIdle();
            }
        } finally {
            docker.closeIdle();
        }
    }

    @Test
    void compilesAndRunsCpp17AndJava21() {
        JudgeProperties properties = properties();
        ObjectMapper objectMapper = JsonMapper.builderWithJackson2Defaults().build();
        DockerSandboxExecutionService sandbox = new DockerSandboxExecutionService(
                new DockerExecutionClient(properties, objectMapper),
                properties,
                objectMapper
        );

        assertProgram(sandbox, Language.CPP17, """
                #include <iostream>
                int main() {
                    long long a, b;
                    std::cin >> a >> b;
                    std::cout << a + b << std::endl;
                    return 0;
                }
                """);
        assertProgram(sandbox, Language.JAVA21, """
                import java.util.Scanner;
                public class Main {
                    public static void main(String[] args) {
                        Scanner scanner = new Scanner(System.in);
                        long a = scanner.nextLong();
                        long b = scanner.nextLong();
                        System.out.println(a + b);
                    }
                }
                """);
    }

    @Test
    void compilesC17MathOnceAndRunsItsArtifactWithSeparateInputs() {
        var properties = properties();
        var mapper = JsonMapper.builderWithJackson2Defaults().build();
        var sandbox = new DockerSandboxExecutionService(new DockerExecutionClient(properties, mapper), properties, mapper);

        var invalid = sandbox.compile("live-c17-invalid", Language.C17, "int main(void) { return ; syntax error; }");
        assertThat(invalid.success()).isFalse();
        assertThat(invalid.diagnostics()).isNotBlank();
        assertThat(invalid.program()).isNull();

        var compilation = sandbox.compile("live-c17-math", Language.C17, """
                #include <math.h>
                #include <stdio.h>
                _Static_assert(__STDC_VERSION__ == 201710L, "C17 required");
                int main(void) {
                    double x;
                    if (scanf("%lf", &x) != 1) return 1;
                    printf("%.0f\\n", sqrt(x));
                    return 0;
                }
                """);
        assertThat(compilation.success()).as(compilation.diagnostics()).isTrue();
        var program = compilation.program();
        assertThat(program.artifact()).isNotEmpty();
        assertThat(program.artifactUploadPath()).isEqualTo("/work");
        for (int root : new int[]{7, 12}) {
            var run = sandbox.run("live-c17-math", program, (root * root) + "\n", 1000, 256);
            assertThat(run.stdout()).isEqualTo(root + "\n");
            assertThat(run.exitCode()).isZero();
            assertThat(run.trustedMetrics()).isTrue();
            assertThat(run.timedOut() || run.memoryExceeded() || run.outputExceeded()).isFalse();
            assertThat(run.metricsVersion()).isEqualTo("rusage-v2");
        }
    }

    @Test
    void checksPythonSyntaxOnceAndRunsFreshIsolatedInterpreters() {
        var properties = properties();
        var mapper = JsonMapper.builderWithJackson2Defaults().build();
        var sandbox = new DockerSandboxExecutionService(new DockerExecutionClient(properties, mapper), properties, mapper);
        var invalid = sandbox.compile("live-python-invalid", Language.PYTHON3, "if True print(1)");
        assertThat(invalid.success()).isFalse();
        assertThat(invalid.diagnostics()).contains("SyntaxError");
        assertThat(invalid.program()).isNull();

        var compilation = sandbox.compile("live-python", Language.PYTHON3, """
                import sys
                import math
                assert sys.flags.isolated and sys.dont_write_bytecode
                value = int(input())
                if value < 0:
                    raise MemoryError("user exception")
                print(math.isqrt(value))
                """);
        assertThat(compilation.success()).as(compilation.diagnostics()).isTrue();
        for (int root : new int[]{7, 12}) {
            var run = sandbox.run("live-python", compilation.program(), (root * root) + "\n", 2000, 32);
            assertThat(run.stdout()).isEqualTo(root + "\n");
            assertThat(run.exitCode()).isZero();
            assertThat(run.trustedMetrics()).isTrue();
            assertThat(run.metricsVersion()).isEqualTo("rusage-v2");
            assertThat(run.timedOut() || run.memoryExceeded() || run.outputExceeded()).isFalse();
        }
        var failure = sandbox.run("live-python-error", compilation.program(), "-1\n", 2000, 32);
        assertThat(failure.exitCode()).isNotZero();
        assertThat(failure.stderr()).contains("MemoryError");
        assertThat(failure.memoryExceeded()).isFalse();
    }

    @Test
    void enforcesWallMemoryAndOutputLimitsForPython() {
        var properties = properties();
        properties.setMaxOutputBytes(8192);
        var mapper = JsonMapper.builderWithJackson2Defaults().build();
        var sandbox = new DockerSandboxExecutionService(new DockerExecutionClient(properties, mapper), properties, mapper);
        var compilation = sandbox.compile("live-python-limits", Language.PYTHON3, """
                import time
                mode = input()
                if mode == 'sleep':
                    time.sleep(3)
                elif mode == 'allocate':
                    data = bytearray(40 * 1024 * 1024)
                elif mode == 'output':
                    print('x' * 16384)
                """);
        assertThat(compilation.success()).as(compilation.diagnostics()).isTrue();
        assertThat(sandbox.run("live-python-sleep", compilation.program(), "sleep\n", 200, 32).timedOut()).isTrue();
        assertThat(sandbox.run("live-python-allocate", compilation.program(), "allocate\n", 2000, 32).memoryExceeded()).isTrue();
        assertThat(sandbox.run("live-python-output", compilation.program(), "output\n", 2000, 32).outputExceeded()).isTrue();
    }

    @Test
    void helloWorldUsesSmallBaselineAdjustedMetrics() {
        JudgeProperties properties = properties();
        properties.getMetrics().setNormalizationEnabled(true);
        ObjectMapper objectMapper = JsonMapper.builderWithJackson2Defaults().build();
        DockerSandboxExecutionService sandbox = new DockerSandboxExecutionService(
                new DockerExecutionClient(properties, objectMapper),
                properties,
                objectMapper
        );

        assertSmallHello(sandbox, Language.CPP17, """
                #include <iostream>
                int main() { std::cout << "Hello" << std::endl; }
                """, 20, 16);
        assertSmallHello(sandbox, Language.JAVA21, """
                public class Main {
                    public static void main(String[] args) { System.out.println("Hello"); }
                }
                """, 100, 64);
    }

    @Test
    void compareColdAndWarmHello() {
        for (boolean normalize : new boolean[]{true, false}) {
            var properties = properties();
            properties.getMetrics().setNormalizationEnabled(normalize);
            var mapper = JsonMapper.builderWithJackson2Defaults().build();
            var sandbox = new DockerSandboxExecutionService(new DockerExecutionClient(properties, mapper), properties, mapper);
            long start = System.nanoTime();
            var compilation = sandbox.compile("live-hello", Language.CPP17,
                    "#include <iostream>\nint main(){std::cout << \"Hello\";}");
            assertThat(compilation.success()).as(compilation.diagnostics()).isTrue();
            long compiled = System.nanoTime();
            for (int i = 0; i < 3; i++) {
                long before = System.nanoTime();
                var run = sandbox.run("live-hello", compilation.program(), "", 1000, 256);
                long elapsed = System.nanoTime() - before;
                assertThat(run.stdout()).isEqualTo("Hello");
                assertThat(run.trustedMetrics()).isTrue();
                if (!normalize) {
                    assertThat(run.timeUs()).isEqualTo(run.cpuTimeUs());
                    assertThat(run.memoryKb()).isEqualTo(run.rawMemoryKb());
                }
                System.out.printf("HELLO normalized=%b case=%d compileMs=%d runMs=%d cpuUs=%d rssKb=%d rawCpuUs=%d rawRssKb=%d wallUs=%d%n",
                        normalize, i, (compiled - start) / 1_000_000, elapsed / 1_000_000,
                        run.timeUs(), run.memoryKb(), run.cpuTimeUs(), run.rawMemoryKb(), run.wallTimeUs());
            }
        }
    }

    private JudgeProperties properties() {
        String host = System.getenv("JUDGE_DOCKER_HOST");
        assertThat(host).as("JUDGE_DOCKER_HOST must be set for the live Docker test").isNotBlank();

        JudgeProperties properties = new JudgeProperties();
        properties.getDocker().setHost(host);
        properties.getDocker().setResourceScope(System.getenv().getOrDefault("CODINGSTAR_LIVE_DOCKER_RESOURCE_SCOPE",
                "codingstar-live-" + java.util.UUID.randomUUID().toString().replace("-", "")));
        properties.getDocker().setAllowInsecure(Boolean.parseBoolean(
                System.getenv().getOrDefault("JUDGE_DOCKER_ALLOW_INSECURE", "false")
        ));
        properties.getDocker().setImage(System.getenv().getOrDefault(
                "JUDGE_DOCKER_IMAGE",
                properties.getDocker().getImage()
        ));
        return properties;
    }

    private void assertSmallHello(
            DockerSandboxExecutionService sandbox,
            Language language,
            String source,
            long maxTimeMs,
            long maxMemoryMb
    ) {
        String owner = "live-hello-" + language.name().toLowerCase();
        DockerSandboxExecutionService.Compilation compilation = sandbox.compile(owner, language, source);
        assertThat(compilation.success())
                .as("%s compilation failed: %s", language, compilation.diagnostics())
                .isTrue();

        DockerSandboxExecutionService.RunResult run = sandbox.run(owner, compilation.program(), "", 1000, 256);
        assertThat(run.trustedMetrics()).isTrue();
        assertThat(run.stdout()).isEqualTo("Hello\n");
        assertThat(run.timeMs()).as("%s normalized CPU: raw=%s us, wall=%s us", language,
                run.cpuTimeUs(), run.wallTimeUs()).isLessThanOrEqualTo(maxTimeMs);
        assertThat(run.memoryKb()).as("%s normalized RSS: raw=%s KB, baseline=%s KB", language,
                run.rawMemoryKb(), run.memoryBaselineKb()).isLessThanOrEqualTo(maxMemoryMb * 1024L);
        assertThat(run.metricsVersion()).startsWith("runtime-baseline-v1");
        System.out.printf(
                "LIVE_METRICS language=%s displayedCpuUs=%d displayedMemoryKb=%d rawCpuUs=%d wallUs=%d rawMemoryKb=%d baselineMemoryKb=%d%n",
                language, run.timeUs(), run.memoryKb(), run.cpuTimeUs(), run.wallTimeUs(),
                run.rawMemoryKb(), run.memoryBaselineKb()
        );
    }

    private void assertProgram(DockerSandboxExecutionService sandbox, Language language, String source) {
        String owner = "live-smoke-" + language.name().toLowerCase();
        DockerSandboxExecutionService.Compilation compilation = sandbox.compile(owner, language, source);
        assertThat(compilation.success())
                .as("%s compilation failed: %s", language, compilation.diagnostics())
                .isTrue();

        DockerSandboxExecutionService.RunResult run = sandbox.run(
                owner,
                compilation.program(),
                "100 200\n",
                1000,
                256
        );
        assertThat(run.trustedMetrics()).as("%s supervisor metrics", language).isTrue();
        assertThat(run.timedOut()).as("%s timeout", language).isFalse();
        assertThat(run.memoryExceeded()).as("%s memory", language).isFalse();
        assertThat(run.outputExceeded()).as("%s output limit", language).isFalse();
        assertThat(run.exitCode()).as("%s exit code; stderr=%s", language, run.stderr()).isZero();
        assertThat(run.stdout()).as("%s stdout", language).isEqualTo("300\n");
    }
}
