package com.example.judge.web;

import com.example.common.properties.JudgeProperties;
import com.example.common.result.Result;
import com.example.judge.api.SandboxExecutionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class ExecutionController {
    private final SandboxExecutionService execution;
    private final JudgeProperties properties;

    @GetMapping("/health")
    public Result<Map<String, String>> live() {
        return Result.success(Map.of("status", "UP"));
    }

    @GetMapping("/internal/v1/health")
    public Result<Map<String, String>> ready() {
        execution.requireReady();
        return Result.success(Map.of("status", "READY"));
    }

    @PostMapping("/internal/v1/compilations")
    public Result<SandboxExecutionService.Compilation> compile(@RequestBody SandboxExecutionService.CompileRequest request) {
        requireOwner(request.owner());
        require(request.language() != null && request.sourceCode() != null && !request.sourceCode().isBlank()
                && request.sourceCode().getBytes(StandardCharsets.UTF_8).length <= properties.getMaxSourceBytes());
        return Result.success(execution.compile(request.owner(), request.language(), request.sourceCode()));
    }

    @PostMapping("/internal/v1/runs")
    public Result<SandboxExecutionService.RunResult> run(@RequestBody SandboxExecutionService.RunRequest request) {
        requireOwner(request.owner());
        var program = request.program();
        require(program != null && program.language() != null && program.artifact() != null
                && program.artifact().length > 0 && program.artifact().length <= properties.getDocker().getMaxArtifactBytes());
        String uploadPath = switch (program.language()) { case CPP17 -> "/work"; case JAVA21 -> "/"; };
        require(uploadPath.equals(program.artifactUploadPath()) && request.input() != null
                && request.input().getBytes(StandardCharsets.UTF_8).length <= 16 * 1024 * 1024 - 1
                && request.timeLimitMs() >= 1 && request.timeLimitMs() <= 60_000
                && request.memoryLimitMb() >= 16 && request.memoryLimitMb() <= 2048);
        return Result.success(execution.run(request.owner(), program, request.input(), request.timeLimitMs(), request.memoryLimitMb()));
    }

    private void requireOwner(String owner) {
        require(owner != null && owner.matches("[A-Za-z0-9_.-]{1,160}"));
    }

    private void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid execution request");
    }
}
