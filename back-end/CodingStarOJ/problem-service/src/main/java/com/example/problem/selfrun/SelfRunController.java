package com.example.problem.selfrun;

import com.example.common.result.Result;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.Language;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/problems/{problemKey}/self-runs")
@RequireRole
@RequiredArgsConstructor
public class SelfRunController {
    private final SelfRunService service;

    public record Request(Language language, String sourceCode, String stdin, String requestKey) { }
    public record Accepted(String runId) { }

    @PostMapping
    public Result<Accepted> create(@PathVariable String problemKey, @RequestBody Request request) {
        return Result.success(new Accepted(service.create(problemKey, request)));
    }

    @GetMapping("/{runId}")
    public Result<SelfRunResult> get(@PathVariable String problemKey, @PathVariable String runId) {
        return Result.success(service.get(problemKey, runId));
    }
}
