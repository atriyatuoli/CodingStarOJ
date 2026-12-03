package com.example.user;

import com.example.common.result.Result;
import com.example.common.properties.AuthProperties;
import com.example.common.properties.JudgeProperties;
import com.example.common.web.config.BrowserSecurityConfig;
import com.example.user.auth.LoginRateLimiter;
import com.example.common.web.exception.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Actual forwarding and failed-login counters at the HTTP boundary, without a business database. */
@SpringBootTest(classes = GatewayForwardingHttpTests.ApiApplication.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "auth.login-counter-store=memory", "management.endpoint.health.group.readiness.include=readinessState",
        "service.gateway.forwarding-token=fixture-forwarding-token", "auth.max-login-failures-per-ip=2"})
@AutoConfigureMockMvc
class GatewayForwardingHttpTests {
    @Autowired
    private MockMvc client;

    @Test
    void authenticatedGatewayClientsHaveSeparateFailedLoginBuckets() throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "first_" + attempt)
                            .header("X-Internal-Client-IP", "198.51.100.11")
                            .header("X-Internal-Gateway-Token", "fixture-forwarding-token"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("198.51.100.11"));
        }
        client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "first_locked")
                        .header("X-Internal-Client-IP", "198.51.100.11")
                        .header("X-Internal-Gateway-Token", "fixture-forwarding-token"))
                .andExpect(status().isTooManyRequests());
        client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "second_source")
                        .header("X-Internal-Client-IP", "198.51.100.12")
                        .header("X-Internal-Gateway-Token", "fixture-forwarding-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("198.51.100.12"));
    }

    @Test
    void aDirectCallerCannotRotateAnUnsignedForwardedAddressToEvadeItsLimit() throws Exception {
        for (int attempt = 0; attempt < 3; attempt++) {
            var response = client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "unsigned_" + attempt)
                    .with(request -> { request.setRemoteAddr("192.0.2.21"); return request; })
                    .header("X-Forwarded-For", "198.51.100." + (30 + attempt))
                    .header("X-Internal-Client-IP", "198.51.100." + (30 + attempt)));
            if (attempt < 2) {
                response.andExpect(status().isOk()).andExpect(jsonPath("$.data").value("192.0.2.21"));
            } else {
                response.andExpect(status().isTooManyRequests());
            }
        }
    }

    @Test
    void wrongOrDuplicateGatewayCredentialsCannotChangeTheSource() throws Exception {
        client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "wrong_gateway")
                        .with(request -> { request.setRemoteAddr("192.0.2.22"); return request; })
                        .header("X-Forwarded-For", "198.51.100.90")
                        .header("X-Internal-Client-IP", "198.51.100.90")
                        .header("X-Internal-Gateway-Token", "wrong-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("192.0.2.22"));
        client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "duplicate_gateway")
                        .with(request -> { request.setRemoteAddr("192.0.2.23"); return request; })
                        .header("X-Forwarded-For", "198.51.100.91")
                        .header("X-Internal-Client-IP", "198.51.100.91")
                        .header("X-Internal-Gateway-Token", "fixture-forwarding-token", "wrong-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("192.0.2.23"));
    }

    @Test
    void aGatewayCredentialCannotForwardAHostnameOrAmbiguousSource() throws Exception {
        client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "hostname_source")
                        .with(request -> { request.setRemoteAddr("192.0.2.24"); return request; })
                        .header("X-Internal-Client-IP", "example.invalid")
                        .header("X-Internal-Gateway-Token", "fixture-forwarding-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("192.0.2.24"));
        client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "multiple_sources")
                        .with(request -> { request.setRemoteAddr("192.0.2.25"); return request; })
                        .header("X-Internal-Client-IP", "198.51.100.80", "198.51.100.81")
                        .header("X-Internal-Gateway-Token", "fixture-forwarding-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("192.0.2.25"));
    }

    @Test
    void anAuthenticatedGatewayCanForwardAnIpv6Source() throws Exception {
        client.perform(post("/api/login-rate-probe").with(csrf()).param("username", "ipv6_source")
                        .header("X-Internal-Client-IP", "2001:db8::41")
                        .header("X-Internal-Gateway-Token", "fixture-forwarding-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("2001:db8::41"));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @ConfigurationPropertiesScan("com.example.common.properties")
    @ComponentScan("com.example.common.web.internal")
    @Import({ProbeController.class, LoginRateLimiter.class, AuthProperties.class, JudgeProperties.class,
            BrowserSecurityConfig.class, GlobalExceptionHandler.class})
    static class ApiApplication {
    }

    @RestController
    @RequiredArgsConstructor
    static class ProbeController {
        private final LoginRateLimiter limiter;

        @PostMapping("/api/login-rate-probe")
        Result<String> failedLogin(HttpServletRequest request, @RequestParam String username) {
            limiter.checkNotLocked(username, request.getRemoteAddr());
            limiter.recordFailure(username, request.getRemoteAddr());
            return Result.success(request.getRemoteAddr());
        }
    }
}
