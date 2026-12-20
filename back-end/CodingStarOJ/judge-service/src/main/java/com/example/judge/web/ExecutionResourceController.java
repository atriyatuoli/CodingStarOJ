package com.example.judge.web;

import com.example.common.result.Result;
import com.example.judge.docker.DockerExecutionClient;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal-token protected aggregate diagnostics; never exposes programs or Docker credentials. */
@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "judge.engine", havingValue = "docker", matchIfMissing = true)
@RequiredArgsConstructor
public class ExecutionResourceController {
    private final DockerExecutionClient docker;

    @GetMapping({"/internal/v1/resources", "/internal/v2/resources"})
    public Result<DockerExecutionClient.ResourceStatus> resources() {
        return Result.success(docker.resourceStatus());
    }
}
