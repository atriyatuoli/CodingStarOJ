package com.example.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.nacos.discovery.enabled=false", "spring.cloud.loadbalancer.cache.enabled=false"})
@AutoConfigureWebTestClient
class GatewayUnavailableHttpTests {
    @Autowired
    private WebTestClient client;

    @Test
    void noDiscoveredCoreReturnsAnExplicitDependencyErrorAndCorrelationId() {
        client.get().uri("/api/health").header("X-Request-Id", "unavailable-core-42").exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("X-Request-Id", "unavailable-core-42")
                .expectBody()
                .jsonPath("$.code").isEqualTo(503)
                .jsonPath("$.message").isEqualTo("Business core unavailable")
                .jsonPath("$.data").isEmpty();
    }

    @Test
    void livenessDoesNotDependOnACoreInstanceOrMakeModelCalls() {
        client.get().uri("/actuator/health/liveness").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }
}
