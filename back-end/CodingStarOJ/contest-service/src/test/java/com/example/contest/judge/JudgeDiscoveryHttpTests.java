package com.example.contest.judge;

import com.example.clients.judge.JudgeServiceClient;

import com.example.common.properties.JudgeServiceProperties;
import com.example.judge.api.SandboxExecutionService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = JudgeDiscoveryHttpTests.ClientApplication.class, properties = {
        "spring.profiles.active=compatibility-test", "spring.cloud.nacos.discovery.enabled=false",
        "spring.cloud.loadbalancer.cache.enabled=false", "judge-service.discovery-enabled=true",
        "judge-service.base-url=http://127.0.0.1:1", "judge-service.token=fixture-judge-token"})
class JudgeDiscoveryHttpTests {
    private static final HttpServer JUDGE = judge();

    @Autowired
    private SandboxExecutionService client;

    @Autowired
    private LoadBalancerClient loadBalancer;

    @Autowired
    private ObjectMapper mapper;

    @DynamicPropertySource
    static void executionInstance(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.oj-judge[0].uri",
                () -> "http://127.0.0.1:" + JUDGE.getAddress().getPort());
    }

    private static HttpServer judge() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v2/health", exchange -> {
                byte[] body = "{\"code\":200,\"data\":{\"status\":\"READY\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("X-Judge-Protocol", "execution-v2");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @AfterAll
    static void stopJudge() {
        JUDGE.stop(0);
    }

    @Test
    void executionUsesTheDiscoveredInstanceInsteadOfTheConfiguredFixedAddress() {
        assertThatCode(client::requireReady).doesNotThrowAnyException();
    }

    @Test
    void missingExecutionInstancesNeverFallBackToAReachableFixedAddress() {
        JudgeServiceProperties properties = new JudgeServiceProperties();
        properties.setDiscoveryEnabled(true);
        properties.setServiceId("missing-judge");
        properties.setBaseUrl("http://127.0.0.1:" + JUDGE.getAddress().getPort());
        properties.setToken("fixture-judge-token");
        var missing = new JudgeServiceClient(properties, mapper, loadBalancer);

        assertThatThrownBy(missing::requireReady).isInstanceOf(IllegalStateException.class)
                .hasMessage("No healthy execution instance available for missing-judge");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @EnableConfigurationProperties(JudgeServiceProperties.class)
    @Import(JudgeServiceClient.class)
    static class ClientApplication {
    }
}
