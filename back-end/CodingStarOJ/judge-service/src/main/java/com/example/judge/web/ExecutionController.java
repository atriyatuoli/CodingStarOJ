package com.example.judge.web;

import com.example.common.properties.JudgeProperties;
import com.example.common.result.Result;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.enums.Language;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;

@RestController
@RequiredArgsConstructor
@Slf4j
public class ExecutionController {
    private final SandboxExecutionService execution;
    private final JudgeProperties properties;

    @GetMapping("/health")
    public Result<Map<String, String>> live() {
        return Result.success(Map.of("status", "UP"));
    }

    @GetMapping({"/internal/v1/health", "/internal/v2/health"})
    public Result<Map<String, String>> ready() {
        execution.requireReady();
        return Result.success(Map.of("status", "READY"));
    }

    @PostMapping("/internal/v1/compilations")
    public Result<SandboxExecutionService.Compilation> compile(@RequestBody SandboxExecutionService.CompileRequest request) {
        requireOwner(request.owner());
        requireSource(request.language(), request.sourceCode());
        return Result.success(execution.compile(request.owner(), request.language(), request.sourceCode()));
    }

    @PostMapping("/internal/v1/runs")
    public Result<SandboxExecutionService.RunResult> run(@RequestBody SandboxExecutionService.RunRequest request) {
        requireOwner(request.owner());
        requireRun(request.program(), request.input(), request.timeLimitMs(), request.memoryLimitMb());
        return Result.success(execution.run(request.owner(), request.program(), request.input(), request.timeLimitMs(), request.memoryLimitMb()));
    }

    @PostMapping("/internal/v2/compilations")
    public Result<SandboxExecutionService.ExecutionResponse<SandboxExecutionService.Compilation>> compileV2(
            @RequestBody SandboxExecutionService.CompileRequestV2 request) {
        require(request.call() != null);
        requireSource(request.language(), request.sourceCode());
        return correlated(request.call(), "compile", () -> execution.compile(
                request.call(), request.language(), request.sourceCode()));
    }

    @PostMapping("/internal/v2/runs")
    public Result<SandboxExecutionService.ExecutionResponse<SandboxExecutionService.RunResult>> runV2(
            @RequestBody SandboxExecutionService.RunRequestV2 request) {
        require(request.call() != null);
        requireRun(request.program(), request.input(), request.timeLimitMs(), request.memoryLimitMb());
        return correlated(request.call(), "run", () -> execution.run(request.call(),
                request.program(), request.input(), request.timeLimitMs(), request.memoryLimitMb()));
    }

    private <T> Result<SandboxExecutionService.ExecutionResponse<T>> correlated(
            SandboxExecutionService.ExecutionCall call, String operation, Supplier<T> action) {
        var attempt = call.attempt();
        log.info("Execution started: task={}, round={}, attempt={}, execution={}, operation={}",
                attempt.taskId(), attempt.round(), attempt.attemptId(), call.executionId(), operation);
        try {
            T result = action.get();
            log.info("Execution completed: execution={}", call.executionId());
            return Result.success(new SandboxExecutionService.ExecutionResponse<>(call, result));
        } catch (RuntimeException ex) {
            log.warn("Execution failed: execution={}", call.executionId());
            throw ex;
        }
    }

    private void requireSource(Language language, String sourceCode) {
        require(language != null && sourceCode != null && !sourceCode.isBlank()
                && sourceCode.getBytes(StandardCharsets.UTF_8).length <= properties.getMaxSourceBytes());
    }

    private void requireRun(SandboxExecutionService.CompiledProgram program, String input, long timeLimitMs, long memoryLimitMb) {
        require(program != null && program.language() != null && program.artifact() != null
                && program.artifact().length > 0 && program.artifact().length <= properties.getDocker().getMaxArtifactBytes());
        String uploadPath = SandboxExecutionService.CompiledProgram.uploadPathFor(program.language());
        boolean python = program.language() == Language.PYTHON3;
        require(uploadPath.equals(program.artifactUploadPath()) && input != null
                && input.getBytes(StandardCharsets.UTF_8).length <= com.example.common.judge.CaseFiles.INPUT
                && timeLimitMs >= 1 && timeLimitMs <= (python ? 120_000 : 60_000)
                && memoryLimitMb >= 16 && memoryLimitMb <= (python ? 4096 : 2048));
    }

    private void requireOwner(String owner) {
        require(owner != null && owner.matches("[A-Za-z0-9_.-]{1,160}"));
    }

    private void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid execution request");
    }
}
