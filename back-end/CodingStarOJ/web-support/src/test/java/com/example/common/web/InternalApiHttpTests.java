package com.example.common.web;

import com.example.common.result.Result;
import com.example.common.http.RequestCorrelationFilter;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.config.BrowserSecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

@SpringBootTest(classes = InternalApiHttpTests.ApiApplication.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "service.internal.assignment-token=fixture-assignment-token",
        "service.internal.caller-tokens.oj-core=fixture-core-token","service.internal.coach-token=fixture-coach-token"})
@AutoConfigureMockMvc
class InternalApiHttpTests {
    @Autowired
    private MockMvc client;

    @Test
    void internalRequestsWithoutCallerCredentialsAreRejectedBeforeTheHandler() throws Exception {
        client.perform(get("/internal/v1/probe").header("X-User-Id", "1").header("X-User-Role", "TEACHER"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("Unauthorized internal caller"));
    }

    @Test
    void configuredCallerCanReadTheInternalFactAndKeepsItsCorrelationId() throws Exception {
        client.perform(get("/internal/v1/probe").header("X-Internal-Caller", "oj-core")
                        .header("X-Internal-Token", "fixture-core-token").header("X-Request-Id", "internal-42"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", "internal-42"))
                .andExpect(jsonPath("$.data").value("internal-fact-fixture"));
    }

    @Test
    void anUnknownCallerCannotReuseAnotherServicesToken() throws Exception {
        client.perform(get("/internal/v1/probe").header("X-Internal-Caller", "unregistered-caller")
                        .header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void aKnownCallerWithTheWrongTokenIsRejectedAndCanTraceTheError() throws Exception {
        client.perform(get("/internal/v1/probe").header("X-Internal-Caller", "oj-core")
                        .header("X-Internal-Token", "wrong-token").header("X-Request-Id", "denied-42"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Request-Id", "denied-42"));
    }

    @Test
    void coachCredentialCanOnlyReadTheIdentityResourceOrUseCoachRoutes() throws Exception {
        client.perform(get("/internal/v1/users/11/identity").header("X-Internal-Caller","oj-coach")
                .header("X-Internal-Token","fixture-coach-token")).andExpect(status().isOk());
        client.perform(get("/internal/v1/probe").header("X-Internal-Caller","oj-coach")
                .header("X-Internal-Token","fixture-coach-token")).andExpect(status().isUnauthorized());
        client.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/internal/v1/users/11/identity")
                .header("X-Internal-Caller","oj-coach").header("X-Internal-Token","fixture-coach-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void assignmentAndCoachTokensArePathAndMethodScoped() throws Exception {
        client.perform(get("/internal/assignments/restriction").header("X-Internal-Caller","oj-coach")
                .header("X-Internal-Token","fixture-coach-token")).andExpect(status().isOk());
        client.perform(get("/internal/v1/users/7/identity").header("X-Internal-Caller","oj-assignment")
                .header("X-Internal-Token","fixture-assignment-token")).andExpect(status().isOk());
        for (String path : java.util.List.of("/internal/v1/probe", "/internal/assignments/restriction",
                "/internal/coach/problems/assignment-targets", "/internal/coach/submissions/5")) {
            client.perform(get(path).header("X-Internal-Caller","oj-assignment")
                    .header("X-Internal-Token","fixture-assignment-token")).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void duplicateCallerHeadersCannotCreateAnAmbiguousIdentity() throws Exception {
        client.perform(get("/internal/v1/probe").header("X-Internal-Caller", "oj-core", "unregistered-caller")
                        .header("X-Internal-Token", "fixture-core-token"))
                .andExpect(status().isUnauthorized());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan("com.example.common.web.internal")
    @Import({ProbeController.class, RequestCorrelationFilter.class, JudgeProperties.class, BrowserSecurityConfig.class})
    static class ApiApplication {
    }

    @RestController
    static class ProbeController {
        @GetMapping({"/internal/v1/probe","/internal/v1/users/{id}/identity","/internal/assignments/restriction"})
        Result<String> probe() {
            return Result.success("internal-fact-fixture");
        }
    }
}
