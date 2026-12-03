package com.example.contest.domain;

import com.example.clients.contest.RemoteContestFactsDirectory;

import com.example.common.exception.BusinessException;
import com.example.common.properties.ContestServiceProperties;
import com.example.pojo.dto.ContestAdmissionDTO;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class RemoteContestFactsHttpTests {
    private static final String ADMISSION = """
            {"code":200,"data":{"contestId":3,"problemId":7,"userId":10,"receivedAt":"2026-10-22T12:00:00",
             "scoringMode":"IOI","problemScore":250,"testSubmission":false}}
            """;
    private HttpServer owner;
    private RemoteContestFactsDirectory directory;
    private volatile String responseBody = ADMISSION;
    private volatile String caller;
    private volatile String token;
    private volatile int responseStatus = 200;
    private volatile int delayBodyMs;

    @BeforeEach
    void setUp() throws Exception {
        owner = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        owner.createContext("/", exchange -> {
            caller = exchange.getRequestHeaders().getFirst("X-Internal-Caller");
            token = exchange.getRequestHeaders().getFirst("X-Internal-Token");
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, bytes.length);
            exchange.getResponseBody().flush();
            try {
                if (delayBodyMs > 0) Thread.sleep(delayBodyMs);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        owner.start();
        var properties = new ContestServiceProperties();
        properties.setBaseUrl("http://127.0.0.1:" + owner.getAddress().getPort());
        properties.setToken("fixture-core-token");
        properties.setTimeoutMs(1000);
        directory = new RemoteContestFactsDirectory(properties, JsonMapper.builder().build(), mock(LoadBalancerClient.class));
    }

    @AfterEach
    void stop() {
        owner.stop(0);
    }

    @Test
    void admissionUsesTheAuthenticatedHttpOwnerAndPreservesTheReceiveInstant() {
        var result = directory.admit(3L, request());

        assertThat(result.problemScore()).isEqualTo(250);
        assertThat(result.receivedAt()).isEqualTo(LocalDateTime.of(2026, 10, 22, 12, 0));
        assertThat(caller).isEqualTo("oj-core");
        assertThat(token).isEqualTo("fixture-core-token");
    }

    @Test
    void missingTrialSnapshotCannotBeInterpretedAsAStudentAdmission() {
        responseBody = ADMISSION.replace(",\"testSubmission\":false", "");

        assertThatThrownBy(() -> directory.admit(3L, request())).isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.getCode()).isEqualTo(503));
    }

    @Test
    void nullTrialSnapshotCannotBeInterpretedAsAStudentAdmission() {
        responseBody = ADMISSION.replace("\"testSubmission\":false", "\"testSubmission\":null");
        assertUnavailable(() -> directory.admit(3L, request()));
    }

    @Test
    void changedReceiveTimeAndTrialIdentityAreNotAcceptedAsAnAdmissionReply() {
        for (String invalid : List.of(ADMISSION.replace("12:00:00", "11:59:59"),
                ADMISSION.replace("\"testSubmission\":false", "\"testSubmission\":true"))) {
            responseBody = invalid;
            assertUnavailable(() -> directory.admit(3L, request()));
        }
    }

    @Test
    void visibilityFailureOrMalformedReplyNeverFallsBackToAnEmptySet() {
        for (String invalid : List.of("{\"code\":200,\"data\":{}}", "{\"code\":200,\"data\":null}",
                "{\"code\":200,\"data\":{\"hiddenProblemIds\":[99]}}", "not-json")) {
            responseBody = invalid;
            assertUnavailable(() -> directory.hiddenProblemIds(List.of(7L)));
        }
        responseStatus = 503;
        responseBody = "{\"code\":503,\"message\":\"private-database-error\"}";
        assertUnavailable(() -> directory.hiddenProblemIds(List.of(7L)));
    }

    @Test
    void permissionFactsAreFetchedAgainAfterAVisibilityChange() {
        responseBody = "{\"code\":200,\"data\":{\"hiddenProblemIds\":[]}}";
        assertThat(directory.hiddenProblemIds(List.of(7L))).isEmpty();
        responseBody = "{\"code\":200,\"data\":{\"hiddenProblemIds\":[7]}}";
        assertThat(directory.hiddenProblemIds(List.of(7L))).containsExactly(7L);
    }

    @Test
    void anOwnerWindowRejectionPreservesThePublicErrorPriority() {
        responseStatus = 409;
        responseBody = "{\"code\":409,\"message\":\"CONTEST_ENDED\",\"data\":null}";
        assertThatThrownBy(() -> directory.admit(3L, request())).isInstanceOfSatisfying(BusinessException.class,
                failure -> {
                    assertThat(failure.getCode()).isEqualTo(409);
                    assertThat(failure.getMessage()).isEqualTo("CONTEST_ENDED");
                });
    }

    @Test
    void responseHeadersDoNotDisableTheBodyDeadline() {
        responseBody = "{\"code\":200,\"data\":{\"hiddenProblemIds\":[]}}";
        delayBodyMs = 1800;
        long started = System.nanoTime();
        assertUnavailable(() -> directory.hiddenProblemIds(List.of(7L)));
        assertThat((System.nanoTime() - started) / 1_000_000L).isLessThan(1700);
    }

    private void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(BusinessException.class, failure -> {
            assertThat(failure.getCode()).isEqualTo(503);
            assertThat(failure.getMessage()).isEqualTo("CONTEST_FACTS_UNAVAILABLE");
        });
    }

    private ContestAdmissionDTO request() {
        return new ContestAdmissionDTO(7L, 10L, false, LocalDateTime.of(2026, 10, 22, 12, 0));
    }
}
