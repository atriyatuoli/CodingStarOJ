package com.example.problem.selfrun;

import com.example.clients.judge.SandboxSlots;
import com.example.common.properties.JudgeProperties;
import com.example.judge.api.SandboxExecutionService;
import com.example.judge.api.SandboxExecutionService.*;
import com.example.pojo.enums.Language;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SelfRunWorkerTests {
    final SandboxExecutionService sandbox = mock(SandboxExecutionService.class);
    final SelfRunWorker worker = new SelfRunWorker(new SandboxSlots(new JudgeProperties()), sandbox);

    @Test
    void runsOnlySuppliedInputAndUsesProblemLimits() {
        var program = new CompiledProgram(Language.CPP17, new byte[]{1}, "");
        when(sandbox.compile(any(ExecutionAttempt.class), eq(Language.CPP17), eq("source")))
                .thenReturn(new Compilation(true, program, "", ""));
        when(sandbox.run(any(ExecutionAttempt.class), eq(program), eq("custom\n"), eq(1200L), eq(128L)))
                .thenReturn(new RunResult(false, false, false, 0, 0, 12, 512, "answer", "debug", true));

        var result = worker.execute("abc", Language.CPP17, "source", "custom\n", 1200, 128);

        assertThat(result).isEqualTo(new SelfRunResult("abc", "SUCCEEDED", "answer", "debug", "", 12L, 512L));
        verify(sandbox).run(argThat((ExecutionAttempt attempt) -> attempt.taskId().equals("selfrun-abc")),
                eq(program), eq("custom\n"), eq(1200L), eq(128L));
    }

    @Test
    void compilerFailureClipsMultibyteDiagnosticsWithoutExecutingProgram() {
        when(sandbox.compile(any(ExecutionAttempt.class), eq(Language.CPP17), eq("bad")))
                .thenReturn(new Compilation(false, null, "错".repeat(8192), "compile failed"));
        var result = worker.execute("abc", Language.CPP17, "bad", "", 1000, 256);
        assertThat(result.status()).isEqualTo("COMPILE_ERROR");
        assertThat(result.diagnostics()).endsWith("[输出已截断]").doesNotContain("�");
        assertThat(result.diagnostics().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(16384);
        verify(sandbox, never()).run(any(ExecutionAttempt.class), any(), anyString(), anyLong(), anyLong());
    }
}
