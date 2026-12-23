package com.example.assignment.client;

import com.example.common.exception.BusinessException;
import com.example.common.http.LimitedHttpBodySubscriber;
import com.example.common.http.ServiceHeaders;
import com.example.common.properties.ProblemServiceProperties;
import com.example.common.properties.UserServiceProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
public class HttpAssignmentDirectory implements AssignmentDirectory {
    private final UserServiceProperties users;
    private final ProblemServiceProperties catalog;
    private final ObjectMapper mapper;
    private final LoadBalancerClient discovery;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @Override
    public List<Student> students(List<String> usernames) {
        return lookup(users.isDiscoveryEnabled(), users.getServiceId(), users.getBaseUrl(), users.getTimeoutMs(),
                "/internal/coach/users/students", Map.of("usernames", usernames), "students", Student[].class);
    }

    @Override
    public List<Problem> problems(List<Long> ids) {
        return lookup(catalog.isDiscoveryEnabled(), catalog.getServiceId(), catalog.getBaseUrl(), catalog.getTimeoutMs(),
                "/internal/coach/problems/assignment-targets", Map.of("problemIds", ids), "problems", Problem[].class);
    }

    private <T> List<T> lookup(boolean discover, String serviceId, String url, int timeoutMs,
                               String path, Object payload, String field, Class<T[]> type) {
        if (users.getToken() == null || users.getToken().isBlank()) throw unavailable();
        try {
            var request = HttpRequest.newBuilder(origin(discover, serviceId, url).resolve(path))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header(ServiceHeaders.INTERNAL_CALLER, users.getCallerId())
                    .header(ServiceHeaders.INTERNAL_TOKEN, users.getToken())
                    .header(ServiceHeaders.REQUEST_ID, ServiceHeaders.currentRequestId())
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload))).build();
            var pending = http.sendAsync(request, info -> new LimitedHttpBodySubscriber(1024 * 1024));
            try {
                var response = pending.get(timeoutMs, TimeUnit.MILLISECONDS);
                if (response.statusCode() != 200 || !MediaType.parseMediaType(
                        response.headers().firstValue("Content-Type").orElse("")).isCompatibleWith(MediaType.APPLICATION_JSON))
                    throw unavailable();
                var body = mapper.readTree(response.body());
                var rows = body.path("data").path(field);
                if (!body.path("code").isInt() || body.path("code").asInt() != 200 || !rows.isArray())
                    throw unavailable();
                return List.of(mapper.treeToValue(rows, type));
            } finally {
                if (!pending.isDone()) pending.cancel(true);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception invalidOrUnavailable) {
            throw unavailable();
        }
    }

    private URI origin(boolean discover, String serviceId, String url) {
        URI endpoint;
        if (discover) {
            var instance = discovery.choose(serviceId);
            if (instance == null) throw unavailable();
            endpoint = instance.getUri();
        } else {
            endpoint = URI.create(url);
        }
        if (!Set.of("http", "https").contains(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !(endpoint.getPath().isEmpty() || "/".equals(endpoint.getPath()))) throw unavailable();
        return endpoint;
    }

    private static BusinessException unavailable() {
        return new BusinessException(503, "暂时无法核验学生或题目，请稍后重试。");
    }
}
