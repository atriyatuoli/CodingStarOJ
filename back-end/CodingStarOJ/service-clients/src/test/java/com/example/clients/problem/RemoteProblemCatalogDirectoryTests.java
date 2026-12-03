package com.example.clients.problem;

import com.example.common.exception.BusinessException;
import com.example.common.properties.ProblemServiceProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class RemoteProblemCatalogDirectoryTests {
    private HttpServer owner;
    private RemoteProblemCatalogDirectory catalog;
    private volatile String response = "{\"code\":200,\"data\":[{\"problemId\":7,\"problemKey\":\"sum\",\"title\":\"Sum\"}]}";
    private volatile int bodyDelayMs;

    @BeforeEach
    void start() throws Exception {
        owner = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        owner.createContext("/", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Caller")).isEqualTo("oj-contest");
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Token")).isEqualTo("fixture-contest-token");
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.flush();
                if (bodyDelayMs > 0) Thread.sleep(bodyDelayMs);
                output.write(bytes);
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        owner.start();
        var properties = new ProblemServiceProperties();
        properties.setBaseUrl("http://127.0.0.1:" + owner.getAddress().getPort());
        properties.setCallerId("oj-contest");
        properties.setToken("fixture-contest-token");
        properties.setTimeoutMs(1000);
        catalog = new RemoteProblemCatalogDirectory(properties, JsonMapper.builderWithJackson2Defaults().build(), mock(LoadBalancerClient.class));
    }

    @AfterEach
    void stop() { owner.stop(0); }

    @Test
    void namesStayWithinTheRequestedScopeAndAnInvalidReplyCannotBecomeAnEmptyCatalog() {
        assertThat(catalog.names(List.of(7L)).get(7L).title()).isEqualTo("Sum");
        response = response.replace("\"problemId\":7", "\"problemId\":8");
        assertThatThrownBy(() -> catalog.names(List.of(7L))).isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.getCode()).isEqualTo(503));
    }

    @Test
    void missingPagePublicationStateIsADependencyFailure() {
        response = """
                {"code":200,"data":{"id":"sum","archived":false,"referenceReady":true,
                 "personalStateAvailable":true,"favorite":false,"solved":false}}
                """;
        assertThatThrownBy(() -> catalog.contestPage("sum", new com.example.pojo.dto.ProblemPageViewerDTO(10L, false)))
                .isInstanceOfSatisfying(BusinessException.class, failure -> {
                    assertThat(failure.getCode()).isEqualTo(503);
                    assertThat(failure.getMessage()).isEqualTo("PROBLEM_FACTS_UNAVAILABLE");
                });
    }

    @Test
    void replyHeadersDoNotExtendTheCompleteBodyDeadline() {
        bodyDelayMs = 2000;
        long started = System.nanoTime();
        assertThatThrownBy(() -> catalog.names(List.of(7L))).isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.getCode()).isEqualTo(503));
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(1800);
    }

    @Test
    void remoteReadinessDoesNotPretendToReserveAProblemForPublication() {
        assertThatThrownBy(() -> catalog.checkForPublication(7L)).isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.getMessage()).isEqualTo("CONTEST_COORDINATION_REQUIRED"));
    }
}
