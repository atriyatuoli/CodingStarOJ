package com.example.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.nacos.discovery.enabled=false", "spring.cloud.loadbalancer.cache.enabled=false",
        "service.gateway.forwarding-token=fixture-forwarding-token"})
class GatewayUnavailableHttpTests {
    @Value("${local.server.port}")
    private int port;

    private WebTestClient client;

    @BeforeEach
    void connectToGateway() {
        client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
    }

    @Test
    void noDiscoveredContestReturnsAnExplicitDependencyErrorAndCorrelationId() {
        client.get().uri("/api/health").header("X-Request-Id", "unavailable-core-42").exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("X-Request-Id", "unavailable-core-42")
                .expectBody()
                .jsonPath("$.code").isEqualTo(503)
                .jsonPath("$.message").isEqualTo("Contest service unavailable")
                .jsonPath("$.data").isEmpty();
    }

    @Test
    void noUserInstanceReturnsAUserDependencyFailureInsteadOfRoutingToTheCore() {
        client.get().uri("/api/auth/me").exchange().expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.code").isEqualTo(503)
                .jsonPath("$.message").isEqualTo("User service unavailable");
    }

    @Test
    void noProblemInstanceReportsTheMissingOwnerWithoutFallingBackToTheCore() {
        client.get().uri("/api/problems").exchange().expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.code").isEqualTo(503)
                .jsonPath("$.message").isEqualTo("Problem service unavailable");
    }

    @Test
    void livenessDoesNotDependOnACoreInstanceOrMakeModelCalls() {
        client.get().uri("/actuator/health/liveness").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }
}
