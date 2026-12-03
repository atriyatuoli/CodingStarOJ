package com.example.contest.controller;

import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.HealthVO;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.CurrentUser;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The judge machine's Docker API runs without TLS or authentication, so its address is effectively
 * a root entry point. This endpoint stays anonymous for liveness checks, which makes the payload
 * itself the only thing keeping that address off the wire.
 */
class HealthControllerTests {
    private static final CurrentUser STUDENT = new CurrentUser(1L, "student", "学生", UserRole.STUDENT);
    private static final CurrentUser TEACHER = new CurrentUser(2L, "teacher", "教师", UserRole.TEACHER);

    private final JudgeProperties judgeProperties = new JudgeProperties();
    private final JudgeServiceProperties judgeService = new JudgeServiceProperties();
    private final HealthController controller = new HealthController(judgeProperties, judgeService);

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    void anonymousCallersSeeLivenessOnly() {
        HealthVO health = controller.health().getData();

        assertThat(health.getStatus()).isEqualTo("UP");
        assertThat(health.getRemoteHost()).isNull();
        assertThat(health.getDockerImage()).isNull();
        assertThat(health.getWorkspaceRoot()).isNull();
        assertThat(health.getRemoteBaseDir()).isNull();
        assertThat(health.getExecutionMode()).isNull();
        assertThat(health.getMaxConcurrentJobs()).isNull();
        assertThat(health.getSupportedLanguages()).isNull();
    }

    @Test
    void studentsAreTreatedLikeAnonymousCallers() {
        AuthContext.bind(STUDENT);

        HealthVO health = controller.health().getData();

        assertThat(health.getStatus()).isEqualTo("UP");
        assertThat(health.getRemoteHost()).isNull();
        assertThat(health.getDockerImage()).isNull();
    }

    @Test
    void teachersStillGetTheFullDiagnostics() {
        AuthContext.bind(TEACHER);

        HealthVO health = controller.health().getData();

        assertThat(health.getStatus()).isEqualTo("UP");
        assertThat(health.getRemoteHost()).isEqualTo(judgeService.getBaseUrl());
        assertThat(health.getDockerImage()).isNull();
        assertThat(health.getWorkspaceRoot()).isNull();
        assertThat(health.getExecutionMode()).isEqualTo("JUDGE_SERVICE");
        assertThat(health.getSupportedLanguages()).isNotEmpty();
    }

    @Test
    void teachersSeeTheLogicalExecutionServiceInDiscoveryMode() throws Exception {
        AuthContext.bind(TEACHER);
        judgeService.setDiscoveryEnabled(true);
        judgeService.setBaseUrl("http://obsolete-judge.invalid:8081");

        String json = JsonMapper.builderWithJackson2Defaults().build().writeValueAsString(controller.health());

        assertThat(json).contains("lb://oj-judge").doesNotContain("obsolete-judge.invalid");
    }

    /**
     * Asserts on the serialized response rather than on getters, because what matters is what
     * reaches the wire — a future field added to HealthVO would be caught here too.
     */
    @Test
    void nothingInTheAnonymousPayloadNamesTheJudgeMachine() throws Exception {
        judgeProperties.getDocker().setHost("http://judge.internal:2375");
        judgeProperties.getDocker().setImage("private/judge-runner:secret");

        String json = JsonMapper.builderWithJackson2Defaults().build().writeValueAsString(controller.health());

        assertThat(json).doesNotContain("judge.internal", "private/judge-runner", "/judge-workspaces");
    }
}
