package com.example.contest.user;

import com.example.clients.user.RemoteUserDirectory;

import com.example.common.properties.UserServiceProperties;
import com.example.pojo.vo.UserPublicProfileVO;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UserServiceClientHttpTests {
    private HttpServer user;
    private RemoteUserDirectory directory;

    @BeforeEach
    void startUserBoundary() throws Exception {
        user = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        user.createContext("/internal/v1/users/profiles/batch", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Caller")).isEqualTo("oj-core");
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Token")).isEqualTo("fixture-core-token");
            assertThat(exchange.getRequestHeaders().getFirst("Cookie")).isNull();
            byte[] response = "{\"code\":200,\"data\":{\"profiles\":[{\"userId\":7,\"nickname\":\"Current name\"}],\"missingUserIds\":[99]}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        user.start();
        var properties = new UserServiceProperties();
        properties.setDiscoveryEnabled(true);
        properties.setBaseUrl("http://127.0.0.1:1");
        properties.setToken("fixture-core-token");
        LoadBalancerClient discovery = mock(LoadBalancerClient.class);
        when(discovery.choose("oj-user")).thenReturn(new DefaultServiceInstance("user-fixture", "oj-user",
                "127.0.0.1", user.getAddress().getPort(), false));
        directory = new RemoteUserDirectory(properties, JsonMapper.builder().build(), discovery);
    }

    @AfterEach
    void stopUserBoundary() {
        user.stop(0);
    }

    @Test
    void profilesComeFromTheDiscoveredUserOwnerWithExplicitMissingIds() {
        var result = directory.findPublicProfiles(List.of(7L, 99L, 7L));

        assertThat(result.profiles()).containsExactly(new UserPublicProfileVO(7L, "Current name"));
        assertThat(result.missingUserIds()).containsExactly(99L);
    }
}
