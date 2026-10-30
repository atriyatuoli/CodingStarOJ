package com.example.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.nacos.discovery.enabled=false", "service.gateway.forwarding-token=fixture-forwarding-token",
        "runtime.enabled=true", "runtime.token=fixture-private-runtime-token", "runtime.instance-id=fixture-gateway",
        "management.endpoints.web.exposure.include=health,codingstar,metrics,shutdown",
        "management.endpoint.shutdown.access=unrestricted"})
class RuntimeOperationsHttpTests {
    @Value("${local.server.port}") private int port;

    @Test
    void managementAliasesAndUnmatchedStopIdentityCannotBypassOperatorAuthorization() {
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        client.get().uri("/actuator;alias=1/codingstar").exchange().expectStatus().isNotFound();
        client.post().uri("/actuator/shutdown").header("X-Runtime-Token", "fixture-private-runtime-token")
                .header("X-Runtime-Instance", "another-instance").exchange().expectStatus().isEqualTo(409);
        client.get().uri("/actuator/health/liveness").exchange().expectStatus().isOk();
    }

    @Test
    void operatorCanSeparateProcessReadinessAndRegistrationWithoutExposingPrivateConfiguration() {
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        client.get().uri("/actuator/codingstar").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/codingstar").header("X-Runtime-Token", "wrong-token")
                .exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/codingstar").header("X-Runtime-Token", "fixture-private-runtime-token")
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.service").isEqualTo("oj-gateway")
                .jsonPath("$.instance").isEqualTo("fixture-gateway")
                .jsonPath("$.pid").isNumber()
                .jsonPath("$.readiness").isEqualTo("ACCEPTING_TRAFFIC")
                .jsonPath("$.registration.state").isEqualTo("DISABLED")
                .consumeWith(response -> assertThat(new String(response.getResponseBody(), java.nio.charset.StandardCharsets.UTF_8))
                        .doesNotContain("fixture-private-runtime-token", "fixture-forwarding-token", "password"));
    }
}
