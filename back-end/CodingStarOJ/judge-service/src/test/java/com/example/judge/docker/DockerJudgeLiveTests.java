package com.example.judge.docker;

import com.example.common.properties.JudgeProperties;
import com.example.pojo.enums.Language;
import com.example.judge.execution.DockerSandboxExecutionService;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in smoke test against a real Docker Engine and the configured judge image. */
@EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_DOCKER_TEST", matches = "true")
class DockerJudgeLiveTests {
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
    void helloWorldUsesSmallBaselineAdjustedMetrics() {
        JudgeProperties properties = properties();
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
