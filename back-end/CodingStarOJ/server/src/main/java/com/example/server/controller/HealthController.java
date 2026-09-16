package com.example.server.controller;

import com.example.common.result.Result;
import com.example.pojo.enums.Language;

import com.example.pojo.vo.HealthVO;
import com.example.common.properties.JudgeProperties;
import com.example.server.auth.AuthContext;
import com.example.server.auth.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Liveness probe. Deliberately carries no {@link com.example.server.auth.RequireRole} so it stays
 * reachable while logged out, which means the payload itself has to be role-aware.
 */
@RestController
@RequestMapping("/api/health")
@RequiredArgsConstructor
public class HealthController {
    private final JudgeProperties judgeProperties;

    @GetMapping
    public Result<HealthVO> health() {
        // Everything beyond "UP" names the judge machine, whose Docker API runs without TLS or
        // auth — publishing that address hands any caller a root entry point to it. Read the
        // identity through AuthContext rather than requireCurrentUser(), which would 401 the
        // anonymous probe this endpoint exists to serve.
        CurrentUser caller = AuthContext.current();
        if (caller == null || !caller.isTeacher()) {
            return Result.success(new HealthVO("UP"));
        }
        JudgeProperties.Docker docker = judgeProperties.getDocker();
        return Result.success(new HealthVO("UP",
                docker.getHost(),
                null,
                "DOCKER_ONE_SHOT",
                docker.getImage(),
                "/work",
                judgeProperties.getMaxConcurrentJobs(),
                List.of(Language.JAVA21, Language.CPP17)));
    }
}
