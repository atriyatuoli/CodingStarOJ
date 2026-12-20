package com.example.judge.gojudge;

import com.example.judge.JudgeApplication;
import com.example.judge.api.SandboxExecutionService;
import com.example.judge.api.SandboxExecutionService.ExecutionAttempt;
import com.example.judge.api.SandboxExecutionService.ExecutionCall;
import com.example.pojo.enums.Language;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "CODINGSTAR_LIVE_GO_JUDGE_TEST", matches = "true")
@SpringBootTest(classes = JudgeApplication.class, properties = {
        "judge.engine=go-judge", "judge-service.token=local-test-only", "spring.cloud.nacos.discovery.enabled=false"})
class GoJudgeLiveTests {
    @Autowired SandboxExecutionService service;

    @ParameterizedTest
    @EnumSource(Language.class)
    void compileAndRunOnRealNode(Language language) {
        String source = switch (language) {
            case C17 -> "#include <stdio.h>\nint main(){int n;scanf(\"%d\",&n);printf(\"%d\",n+1);}";
            case CPP17 -> "#include <iostream>\nint main(){int n;std::cin>>n;std::cout<<n+1;}";
            case JAVA21 -> """
                    class Main {
                        static class Add { int next(int i) { return i + 1; } }
                        public static void main(String[] args) {
                            System.out.print(new Add().next(new java.util.Scanner(System.in).nextInt()));
                        }
                    }
                    """;
            case PYTHON3 -> "print(int(input())+1,end='')";
        };
        service.requireReady();
        var attempt = new ExecutionAttempt("live-" + language, 1L, UUID.randomUUID().toString());
        var compiled = service.compile(call(attempt), language, source);
        assertThat(compiled.success()).as("%s %s", compiled.message(), compiled.diagnostics()).isTrue();
        for (int i = 1; i <= 2; i++) {
            var run = service.run(call(attempt), compiled.program(), i + "\n", 5000, 256);
            assertThat(run.stdout()).as("%s", run).isEqualTo(String.valueOf(i + 1));
            assertThat(run.trustedMetrics()).isTrue();
            assertThat(run.timedOut() || run.memoryExceeded() || run.outputExceeded()).isFalse();
            assertThat(run.exitCode()).isZero();
        }
        // A different attempt must work with just the protocol bytes.
        assertThat(service.run("fresh", compiled.program(), "9\n", 5000, 256).stdout()).isEqualTo("10");
    }

    @Test
    void enforcesLimitsOnRealNode() {
        var program = service.compile("limits", Language.C17, """
                #include <stdio.h>
                #include <stdlib.h>
                int main() {
                    int mode = getchar();
                    if (mode == 't') for (;;) {}
                    if (mode == 'm') {
                        volatile char *p = malloc(64 * 1024 * 1024);
                        if (!p) return 2;
                        for (int i = 0; i < 64 * 1024 * 1024; i += 4096) p[i] = 1;
                        return 0;
                    }
                    for (int i = 0; i < 10000; i++) printf("%01024d", i);
                }
                """).program();
        assertThat(service.run("limits", program, "t", 300, 128).timedOut()).isTrue();
        assertThat(service.run("limits", program, "m", 5000, 32).memoryExceeded()).isTrue();
        assertThat(service.run("limits", program, "o", 5000, 128).outputExceeded()).isTrue();
    }

    @Test
    void distinguishesCompileAndRunErrors() {
        assertThat(service.compile("ce", Language.CPP17, "int main( {").success()).isFalse();
        var program = service.compile("re", Language.C17, "int main(){return 7;}").program();
        assertThat(service.run("re", program, "", 2000, 128).exitCode()).isEqualTo(7);
    }

    private ExecutionCall call(ExecutionAttempt attempt) {
        return new ExecutionCall(attempt, UUID.randomUUID().toString());
    }
}
