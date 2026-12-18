package com.example.clients.judge;

import com.example.common.properties.JudgeServiceProperties;
import com.example.pojo.enums.Language;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in check of the actual core adapter -> judge process -> Docker boundary. No business database. */
@EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_JUDGE_TEST", matches = "true")
class JudgeServiceLiveTests {
    @Test
    void compilesAndRunsSupportedLanguagesThroughThePrivateApi() {
        JudgeServiceProperties properties = new JudgeServiceProperties();
        properties.setBaseUrl(System.getenv().getOrDefault("JUDGE_SERVICE_BASE_URL", properties.getBaseUrl()));
        properties.setToken(System.getenv("JUDGE_SERVICE_TOKEN"));
        assertThat(properties.getToken()).as("JUDGE_SERVICE_TOKEN must be configured").isNotBlank();
        JudgeServiceClient client = new JudgeServiceClient(properties, JsonMapper.builderWithJackson2Defaults().build());
        client.requireReady();
        assertProgram(client, Language.C17, """
                #include <stdio.h>
                int main(void) {
                    int a, b;
                    if (scanf("%d %d", &a, &b) != 2) return 1;
                    printf("%d\\n", a + b);
                    return 0;
                }
                """);
        assertProgram(client, Language.PYTHON3, "print(sum(map(int, input().split())))");
        assertProgram(client, Language.CPP17, """
                #include <iostream>
                int main() {
                    long long a, b;
                    std::cin >> a >> b;
                    std::cout << a + b << std::endl;
                }
                """);
        assertProgram(client, Language.JAVA21, """
                import java.io.BufferedReader;
                import java.io.InputStreamReader;
                import java.util.StringTokenizer;
                public class Main {
                    public static void main(String[] args) throws Exception {
                        StringTokenizer tokens = new StringTokenizer(new BufferedReader(new InputStreamReader(System.in)).readLine());
                        System.out.println(Long.parseLong(tokens.nextToken()) + Long.parseLong(tokens.nextToken()));
                    }
                }
                """);
    }

    private void assertProgram(JudgeServiceClient client, Language language, String source) {
        String owner = "live-api-" + UUID.randomUUID();
        var compilation = client.compile(owner, language, source);
        assertThat(compilation.success()).as("%s compilation: %s", language, compilation.diagnostics()).isTrue();
        // A returned artifact can be reused across requests; no node-local workspace handle is needed.
        for (String input : new String[]{"21 21\n", "-7 49\n"}) {
            var run = client.run(owner, compilation.program(), input, 1000, 256);
            assertThat(run.trustedMetrics()).as("%s supervisor metrics", language).isTrue();
            assertThat(run.timedOut() || run.memoryExceeded() || run.outputExceeded()).isFalse();
            assertThat(run.exitCode()).as("%s stderr: %s", language, run.stderr()).isZero();
            assertThat(run.stdout()).isEqualTo("42\n");
            assertThat(run.metricsVersion()).isIn("rusage-v2",
                    "runtime-baseline-v1-" + language.name().toLowerCase(java.util.Locale.ROOT));
        }
    }
}
