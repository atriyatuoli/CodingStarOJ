package com.example.contest.user;

import com.example.clients.user.RemoteUserDirectory;

import com.example.common.exception.BusinessException;
import com.example.common.properties.UserServiceProperties;
import com.example.pojo.enums.UserRole;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Remote user protocol failures must never become anonymous identities or partial rankings. */
class UserServiceFailureHttpTests {
    private HttpServer user;
    private ExecutorService workers;
    private UserServiceProperties properties;
    private LoadBalancerClient discovery;
    private RemoteUserDirectory directory;

    @BeforeEach
    void startUserBoundary() throws Exception {
        user = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        workers = Executors.newVirtualThreadPerTaskExecutor();
        user.setExecutor(workers);
        user.start();
        properties = new UserServiceProperties();
        properties.setDiscoveryEnabled(true);
        properties.setBaseUrl("http://127.0.0.1:" + user.getAddress().getPort());
        properties.setToken("fixture-core-token");
        discovery = mock(LoadBalancerClient.class);
        when(discovery.choose("oj-user")).thenReturn(new DefaultServiceInstance("user-fixture", "oj-user",
                "127.0.0.1", user.getAddress().getPort(), false));
        directory = client();
    }

    @AfterEach
    void stopUserBoundary() {
        user.stop(0);
        workers.shutdownNow();
    }

    @Test
    void everyIdentityLookupReadsCurrentRoleAndOnlyExplicitAbsenceReturnsNull() {
        AtomicInteger calls = new AtomicInteger();
        user.createContext("/", exchange -> {
            int call = calls.incrementAndGet();
            if (call == 3) reply(exchange, 404, "{\"code\":404,\"message\":\"USER_NOT_FOUND\",\"data\":null}");
            else reply(exchange, 200, "{\"code\":200,\"data\":{\"userId\":7,\"username\":\"account\",\"role\":\""
                    + (call == 1 ? "TEACHER" : "STUDENT") + "\"}}");
        });
        assertThat(directory.findIdentity(7L).role()).isEqualTo(UserRole.TEACHER);
        assertThat(directory.findIdentity(7L).role()).isEqualTo(UserRole.STUDENT);
        assertThat(directory.findIdentity(7L)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"code\":200,\"data\":{\"userId\":8,\"username\":\"x\",\"role\":\"TEACHER\"}}",
            "{\"code\":200,\"data\":{\"userId\":7,\"username\":\"x\",\"role\":\"UNKNOWN\"}}",
            "{\"code\":200,\"data\":{\"userId\":7,\"role\":\"STUDENT\"}}", "not-json"})
    void malformedIdentitiesAreUnavailableInsteadOfAnonymousOrAuthorized(String body) {
        user.createContext("/", exchange -> reply(exchange, 200, body));
        assertUnavailable(() -> directory.findIdentity(7L));
    }

    @Test
    void unrelated404DoesNotInvalidateAnAccount() {
        user.createContext("/", exchange -> reply(exchange, 404, "{\"code\":404,\"message\":\"Not Found\"}"));
        assertUnavailable(() -> directory.findIdentity(7L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"profiles\":[],\"missingUserIds\":[]}",
            "{\"profiles\":[{\"userId\":7},{\"userId\":7}],\"missingUserIds\":[]}",
            "{\"profiles\":[{\"userId\":8}],\"missingUserIds\":[]}",
            "{\"profiles\":[{\"userId\":7}],\"missingUserIds\":[7]}"})
    void incompleteDuplicateOrUnrequestedProfilesCannotProduceAPartialLeaderboard(String body) {
        user.createContext("/", exchange -> reply(exchange, 200, "{\"code\":200,\"data\":" + body + "}"));
        assertUnavailable(() -> directory.findPublicProfiles(List.of(7L)));
    }

    @Test
    void batchesAboveTheProtocolLimitAreCompletedWithoutTruncation() {
        AtomicInteger calls = new AtomicInteger();
        var mapper = JsonMapper.builder().build();
        user.createContext("/", exchange -> {
            var ids = mapper.readTree(exchange.getRequestBody()).get("userIds");
            assertThat(ids.size()).isLessThanOrEqualTo(200);
            calls.incrementAndGet();
            reply(exchange, 200, "{\"code\":200,\"data\":{\"profiles\":[],\"missingUserIds\":" + ids + "}}");
        });
        var ids = LongStream.rangeClosed(1, 205).boxed().toList();
        assertThat(directory.findPublicProfiles(ids).missingUserIds()).containsExactlyElementsOf(ids);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(directory.findPublicProfiles(List.of()).profiles()).isEmpty();
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void missingDiscoveryInstanceNeverFallsBackToTheConfiguredFixedAddress() {
        AtomicInteger calls = new AtomicInteger();
        user.createContext("/", exchange -> { calls.incrementAndGet(); reply(exchange, 200, "{}"); });
        when(discovery.choose("oj-user")).thenReturn(null);
        assertUnavailable(() -> directory.findIdentity(7L));
        assertThat(calls.get()).isZero();
    }

    @Test
    void discoveryFailureIsAnExplicitDependencyFailure() {
        when(discovery.choose("oj-user")).thenThrow(new IllegalStateException("private registry diagnostic"));
        assertUnavailable(() -> directory.findIdentity(7L));
    }

    @Test
    void aStalledResponseBodyIsBoundedByTheConfiguredTimeout() {
        properties.setTimeoutMs(150);
        directory = client();
        user.createContext("/", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 1024);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            try { Thread.sleep(2000); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        Instant started = Instant.now();
        assertUnavailable(() -> directory.findIdentity(7L));
        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void oversizedResponseCannotExhaustTheCaller() {
        user.createContext("/", exchange -> reply(exchange, 200, " ".repeat(262145)));
        assertUnavailable(() -> directory.findIdentity(7L));
    }

    private RemoteUserDirectory client() {
        return new RemoteUserDirectory(properties, JsonMapper.builder().build(), discovery);
    }

    private void assertUnavailable(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getCode()).isEqualTo(503);
            assertThat(ex.getMessage()).isEqualTo("User service unavailable");
        });
    }

    private void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
