package com.example.assignment;

import com.example.assignment.client.AssignmentDirectory;
import com.example.assignment.client.HttpAssignmentDirectory;
import com.example.common.exception.BusinessException;
import com.example.common.properties.ProblemServiceProperties;
import com.example.common.properties.UserServiceProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class HttpAssignmentDirectoryTests {
    @Test
    void assignmentIdentityAndBatchProjectionWorkWithDirectAndDiscoveredOrigins() throws Exception {
        var mapper = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/coach/", exchange -> {
            var request = mapper.readTree(exchange.getRequestBody());
            boolean student = exchange.getRequestURI().getPath().equals("/internal/coach/users/students");
            boolean matches = student ? request.path("usernames").path(0).asString().equals("alice")
                    : exchange.getRequestURI().getPath().equals("/internal/coach/problems/assignment-targets")
                    && request.path("problemIds").path(0).asLong() == 9;
            boolean valid = matches && exchange.getRequestMethod().equals("POST")
                    && "oj-assignment".equals(exchange.getRequestHeaders().getFirst("X-Internal-Caller"))
                    && "fixture-assignment".equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            String payload = student ? """
                    {"code":200,"data":{"students":[{"id":42,"username":"alice"}]}}
                    """ : """
                    {"code":200,"data":{"problemIds":[9],"problems":[{"id":9,"problemKey":"P09","title":"Sum"}]}}
                    """;
            byte[] response = payload.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(valid ? 200 : 403, response.length);
            try (var body = exchange.getResponseBody()) {
                body.write(response);
            }
        });
        server.start();
        try {
            var origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var users = new UserServiceProperties();
            users.setBaseUrl(origin.toString());
            users.setCallerId("oj-assignment");
            users.setToken("fixture-assignment");
            var catalog = new ProblemServiceProperties();
            catalog.setDiscoveryEnabled(true);
            var discovery = mock(LoadBalancerClient.class);
            var instance = mock(ServiceInstance.class);
            when(instance.getUri()).thenReturn(origin);
            when(discovery.choose("oj-problem")).thenReturn(instance);
            var directory = new HttpAssignmentDirectory(users, catalog, mapper, discovery);
            assertThat(directory.students(List.of("alice"))).containsExactly(new AssignmentDirectory.Student(42, "alice"));
            assertThat(directory.problems(List.of(9L))).containsExactly(new AssignmentDirectory.Problem(9, "P09", "Sum"));
            verify(discovery).choose("oj-problem");
            verifyNoMoreInteractions(discovery);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void discoveryFailureNeverFallsBackToTheConfiguredOrigin() {
        var users = new UserServiceProperties();
        users.setDiscoveryEnabled(true);
        users.setToken("fixture-assignment");
        users.setCallerId("oj-assignment");
        var discovery = mock(LoadBalancerClient.class);
        var directory = new HttpAssignmentDirectory(users, new ProblemServiceProperties(), new ObjectMapper(), discovery);
        assertThatThrownBy(() -> directory.students(List.of("alice"))).isInstanceOf(BusinessException.class);
        verify(discovery).choose("oj-user");
    }
}
