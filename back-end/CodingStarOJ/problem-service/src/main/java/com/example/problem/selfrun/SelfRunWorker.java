package com.example.problem.selfrun;

import com.example.clients.judge.ExecutionRequestException;
import com.example.clients.judge.SandboxSlots;
import com.example.judge.api.SandboxExecutionService;
import com.example.judge.api.SandboxExecutionService.ExecutionAttempt;
import com.example.judge.api.SandboxExecutionService.RunResult;
import com.example.pojo.enums.Language;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

@Component
@RequiredArgsConstructor
@Slf4j
public class SelfRunWorker {
    private static final int DISPLAY_BYTES = 16 * 1024;
    private static final String TRUNCATED = "\n[输出已截断]";
    private final SandboxSlots slots;
    private final SandboxExecutionService sandbox;

    public SelfRunResult execute(String runId, Language language, String source, String stdin,
                                 long timeLimitMs, long memoryLimitMb) {
        try {
            return slots.tryCall(() -> {
                var attempt = ExecutionAttempt.verification(SandboxExecutionService.SELF_RUN_TASK_PREFIX + runId);
                var compilation = sandbox.compile(attempt, language, source);
                if (!compilation.success()) {
                    String diagnostics = compilation.diagnostics().isBlank()
                            ? compilation.message() : compilation.diagnostics();
                    return new SelfRunResult(runId, "COMPILE_ERROR", "", "", display(diagnostics), null, null);
                }
                var run = sandbox.run(attempt, compilation.program(), stdin, timeLimitMs, memoryLimitMb);
                if (!run.trustedMetrics()) {
                    if (!run.memoryExceeded() && !run.timedOut()) return status(runId, "SYSTEM_ERROR");
                    return new SelfRunResult(runId, run.memoryExceeded() ? "MEMORY_LIMIT" : "TIME_LIMIT",
                            display(run.stdout()), display(run.stderr()), display(compilation.diagnostics()), null, null);
                }
                return new SelfRunResult(runId, outcome(run), display(run.stdout()), display(run.stderr()),
                        display(compilation.diagnostics()), run.timeMs(), run.memoryKb());
            }).orElseGet(() -> status(runId, "BUSY"));
        } catch (ExecutionRequestException failure) {
            return status(runId, failure.getReason() == ExecutionRequestException.Reason.CAPACITY_EXHAUSTED
                    ? "BUSY" : "SYSTEM_ERROR");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return status(runId, "SYSTEM_ERROR");
        } catch (Exception failure) {
            log.warn("Self-run {} failed with {}", runId, failure.getClass().getSimpleName());
            return status(runId, "SYSTEM_ERROR");
        }
    }

    static SelfRunResult status(String runId, String status) {
        return new SelfRunResult(runId, status, "", "", "", null, null);
    }

    private static String outcome(RunResult run) {
        if (run.outputExceeded()) return "OUTPUT_LIMIT";
        if (run.memoryExceeded()) return "MEMORY_LIMIT";
        if (run.timedOut()) return "TIME_LIMIT";
        if (run.exitCode() != 0 || run.signal() != 0) return "RUNTIME_ERROR";
        return "SUCCEEDED";
    }

    private static String display(String value) {
        if (value == null) return "";
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= DISPLAY_BYTES) return value;
        int end = DISPLAY_BYTES - TRUNCATED.getBytes(StandardCharsets.UTF_8).length;
        while ((bytes[end] & 0xc0) == 0x80) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8) + TRUNCATED;
    }
}
