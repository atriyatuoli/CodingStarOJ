package com.example.contest.controller;

import com.example.common.result.Result;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.HealthVO;
import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 健康检查控制器
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Tag(name = "系统管理", description = "系统健康检查相关接口")
@RestController
@RequestMapping("/api/health")
@RequiredArgsConstructor
public class HealthController {
    private final JudgeProperties judgeProperties;
    private final JudgeServiceProperties judgeServiceProperties;

    @Operation(summary = "健康检查", description = "检查系统运行状态，教师角色可查看详细信息")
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
        return Result.success(new HealthVO("UP",
                judgeServiceProperties.isDiscoveryEnabled()
                        ? "lb://" + judgeServiceProperties.getServiceId()
                        : judgeServiceProperties.getBaseUrl(),
                null,
                "JUDGE_SERVICE",
                null,
                null,
                judgeProperties.getMaxConcurrentJobs(),
                List.of(Language.JAVA21, Language.CPP17)));
    }
}
