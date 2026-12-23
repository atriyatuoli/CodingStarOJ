package com.example.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;

/** Exercises public HTTP, owner discovery and an available retired-core trap. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.cloud.nacos.discovery.enabled=false", "spring.cloud.loadbalancer.cache.enabled=false",
                "service.gateway.forwarding-token=fixture-forwarding-token", "service.gateway.trusted-proxy-addresses=127.0.0.1"})
class GatewayHttpTests {
    private static final HttpServer CORE = owner("oj-core");
    private static final HttpServer USER = user();
    private static final HttpServer PROBLEM = owner("oj-problem");
    private static final HttpServer COACH = owner("oj-coach");
    private static final HttpServer ASSIGNMENT = owner("oj-assignment");
    private static final HttpServer CONTEST = owner("oj-contest");

    @Value("${local.server.port}")
    private int port;

    private WebTestClient client;

    @BeforeEach
    void connectToGateway() {
        client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
    }

    @DynamicPropertySource
    static void discoveredOwners(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.oj-assignment[0].uri",
                () -> "http://127.0.0.1:" + ASSIGNMENT.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.oj-coach[0].uri",
                () -> "http://127.0.0.1:" + COACH.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.oj-core[0].uri",
                () -> "http://127.0.0.1:" + CORE.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.oj-user[0].uri",
                () -> "http://127.0.0.1:" + USER.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.oj-problem[0].uri",
                () -> "http://127.0.0.1:" + PROBLEM.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.oj-contest[0].uri",
                () -> "http://127.0.0.1:" + CONTEST.getAddress().getPort());
    }

    private static HttpServer user() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/auth/me", exchange -> {
                byte[] body = "{\"code\":200,\"data\":{\"username\":\"user-service-account\"}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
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

    private static HttpServer owner(String serviceId) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/admin/problem-generations/apg_test/events", exchange -> {
                try (exchange) {
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, 0);
                    String cursor = exchange.getRequestHeaders().getFirst("Last-Event-ID");
                    exchange.getResponseBody().write(("id:6\nevent:stage\ndata:" + cursor + "\n\n").getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseBody().flush();
                }
            });
            server.createContext("/api/", exchange -> {
                byte[] body = JsonMapper.builder().build().writeValueAsBytes(Map.of("code", 200, "data", Map.of(
                        "owner", serviceId, "path", exchange.getRequestURI().getPath(),
                        "cookie", Objects.toString(exchange.getRequestHeaders().getFirst("Cookie"), ""))));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.createContext("/api/health", exchange -> {
                byte[] body = "{\"code\":200,\"message\":\"success\",\"data\":{\"status\":\"UP\"}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.createContext("/api/contests/fixture/session", exchange -> {
                var headers = exchange.getRequestHeaders();
                byte[] body = JsonMapper.builder().build().writeValueAsBytes(Map.of("code", 200, "data", Map.of(
                        "cookie", Objects.toString(headers.getFirst("Cookie"), ""),
                        "csrf", Objects.toString(headers.getFirst("X-CSRF-TOKEN"), ""),
                        "requestId", Objects.toString(headers.getFirst("X-Request-Id"), ""),
                        "internalToken", Objects.toString(headers.getFirst("X-Internal-Token"), ""),
                        "userId", Objects.toString(headers.getFirst("X-User-Id"), ""),
                        "judgeToken", Objects.toString(headers.getFirst("X-Judge-Token"), ""),
                        "forwarded", Objects.toString(headers.getFirst("Forwarded"), ""),
                        "sourceIp", Objects.toString(headers.getFirst("X-Internal-Client-IP"), ""),
                        "forwardedFor", Objects.toString(headers.getFirst("X-Forwarded-For"), ""),
                        "gatewayToken", Objects.toString(headers.getFirst("X-Internal-Gateway-Token"), ""))));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().add("Set-Cookie", "JSESSIONID=fixture-session; Path=/; HttpOnly; SameSite=Lax");
                exchange.getResponseHeaders().add("Set-Cookie", "XSRF-TOKEN=fixture-csrf; Path=/; SameSite=Lax");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.createContext("/api/internal", exchange -> {
                byte[] body = "{\"code\":200,\"data\":\"must-not-be-public\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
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

    @Test
    void forwardsStageStreamAndResumeCursor() {
        client.get().uri("/api/admin/problem-generations/apg_test/events").header("Last-Event-ID", "5")
                .exchange().expectStatus().isOk().expectHeader().contentTypeCompatibleWith("text/event-stream")
                .expectBody().consumeWith(body -> org.assertj.core.api.Assertions.assertThat(
                        new String(body.getResponseBody(), StandardCharsets.UTF_8)).contains("event:stage", "data:5"));
    }

    @Test
    void assignmentRoutesTakePrecedenceOverCoachRoutes() {
        Map.of("/api/admin/coach/assignments", "oj-assignment",
               "/api/admin/coach/assignments/42", "oj-assignment",
               "/api/coach/assignments", "oj-assignment",
               "/api/coach/chat", "oj-coach",
               "/api/coach/submissions/42/eligibility", "oj-coach").forEach((path, expected) ->
                client.get().uri(path).exchange().expectStatus().isOk()
                        .expectBody().jsonPath("$.data.owner").isEqualTo(expected)
                        .jsonPath("$.data.path").isEqualTo(path));
        client.get().uri("/internal/assignments/restriction").exchange().expectStatus().isNotFound();
    }

    @AfterAll
    static void stopOwners() {
        COACH.stop(0);
        ASSIGNMENT.stop(0);
        CORE.stop(0);
        USER.stop(0);
        PROBLEM.stop(0);
        CONTEST.stop(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/contests", "/api/contests/3", "/api/contests/3/registration",
            "/api/contests/3/leaderboard", "/api/admin/contests", "/api/admin/contests/3/leaderboard/rebuild"})
    void contestPublicAndManagementPathsUseTheirOwnDiscoveredOwner(String path) {
        client.get().uri(path).header("Cookie", "JSESSIONID=shared-session").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.data.owner").isEqualTo("oj-contest")
                .jsonPath("$.data.path").isEqualTo(path)
                .jsonPath("$.data.cookie").isEqualTo("JSESSIONID=shared-session");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/problems", "/api/problems/sum/favorite", "/api/problem-tags",
            "/api/admin/problems", "/api/admin/problems/sum/test-cases",
            "/api/problems/sum/solutions", "/api/problems/sum/test-case-generations",
            "/api/test-case-generations/fixture/promote", "/api/admin/problem-generations",
            "/api/admin/problem-generations/fixture/publish"})
    void problemAndBothAiWorkflowsUseTheIndependentDiscoveredOwner(String path) {
        client.get().uri(path).header("Cookie", "JSESSIONID=shared-session").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.data.owner").isEqualTo("oj-problem")
                .jsonPath("$.data.path").isEqualTo(path)
                .jsonPath("$.data.cookie").isEqualTo("JSESSIONID=shared-session");
    }

    @Test
    void anUnmappedApiPathCannotFallBackToTheRetiredCore() {
        client.get().uri("/api/session").exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo(404);
    }

    @Test
    void accountRequestsUseTheIndependentDiscoveredUserService() {
        client.get().uri("/api/auth/me").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.data.username").isEqualTo("user-service-account");
    }

    @Test
    void publicApiKeepsItsPathAndResultEnvelopeThroughTheDiscoveredContestOwner() {
        client.get().uri("/api/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.code").isEqualTo(200)
                .jsonPath("$.message").isEqualTo("success")
                .jsonPath("$.data.status").isEqualTo("UP");
    }

    @Test
    void cookiesAndCsrfPassThroughWhileReservedIdentityHeadersAreRemoved() {
        client.get().uri("/api/contests/fixture/session")
                .header("Cookie", "JSESSIONID=fixture-session")
                .header("X-CSRF-TOKEN", "fixture-csrf")
                .header("X-Request-Id", "gateway-contract-42")
                .header("X-Internal-Token", "browser-forgery")
                .header("X-User-Id", "1")
                .header("X-Judge-Token", "browser-forgery")
                .header("Forwarded", "for=198.51.100.1;proto=https")
                .header("X-Forwarded-For", "198.51.100.1")
                .header("X-Internal-Gateway-Token", "browser-forgery")
                .header("X-Internal-Client-IP", "198.51.100.2")
                .exchange().expectStatus().isOk()
                .expectHeader().valueEquals("X-Request-Id", "gateway-contract-42")
                .expectHeader().valueEquals("Set-Cookie",
                        "JSESSIONID=fixture-session; Path=/; HttpOnly; SameSite=Lax",
                        "XSRF-TOKEN=fixture-csrf; Path=/; SameSite=Lax")
                .expectBody()
                .jsonPath("$.data.cookie").isEqualTo("JSESSIONID=fixture-session")
                .jsonPath("$.data.csrf").isEqualTo("fixture-csrf")
                .jsonPath("$.data.requestId").isEqualTo("gateway-contract-42")
                .jsonPath("$.data.internalToken").isEqualTo("")
                .jsonPath("$.data.userId").isEqualTo("")
                .jsonPath("$.data.judgeToken").isEqualTo("")
                .jsonPath("$.data.forwarded").isEqualTo("")
                .jsonPath("$.data.forwardedFor").isEqualTo("")
                .jsonPath("$.data.sourceIp").isEqualTo("127.0.0.1")
                .jsonPath("$.data.gatewayToken").isEqualTo("fixture-forwarding-token");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/internal/v1/probe", "/api/internal;v=1/v1/probe", "/api;v=1/internal/v1/probe"})
    void internalNamespacesAreNeverRoutedFromThePublicEntry(String path) {
        client.get().uri(path)
                .header("X-Internal-Caller", "oj-core").header("X-Internal-Token", "browser-forgery")
                .exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo(404);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/internal/v1/health", "/oj-core/internal/v1/probe", "/oj-contest/internal/v1/probe", "/oj-judge/health"})
    void serviceNamesAndInternalPathsDoNotCreatePublicRoutes(String path) {
        client.get().uri(path).exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo(404);
    }

    @Test
    void trustedProxyForwardsDistinctLoginSources() {
        for (String ip : java.util.List.of("192.0.2.10", "192.0.2.11")) {
            client.get().uri("/api/contests/fixture/session").header("X-Real-IP", ip)
                    .exchange().expectStatus().isOk().expectBody().jsonPath("$.data.sourceIp").isEqualTo(ip);
        }
    }

    @Test
    void malformedCorrelationValuesAreReplacedBeforeForwarding() {
        client.get().uri("/api/contests/fixture/session").header("X-Request-Id", "unsafe id with spaces")
                .exchange().expectStatus().isOk()
                .expectHeader().valueMatches("X-Request-Id", "[0-9a-f-]{36}")
                .expectBody().jsonPath("$.data.requestId").value(value ->
                        org.assertj.core.api.Assertions.assertThat(value.toString()).matches("[0-9a-f-]{36}"));
    }
}
