package com.example.problem.domain;

import com.example.common.coach.CoachRunPermission;
import com.example.common.exception.BusinessException;
import com.example.common.http.LimitedHttpBodySubscriber;
import com.example.common.http.ServiceHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Component
final class CoachRunAuthority {
    private final URI base;
    private final boolean discoveryEnabled;
    private final String token;
    private final LoadBalancerClient discovery;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    CoachRunAuthority(@Value("${coach-service.base-url}") URI base,
                      @Value("${spring.cloud.nacos.discovery.enabled:false}") boolean discoveryEnabled,
                      @Value("${coach-service.token}") String token, LoadBalancerClient discovery, ObjectMapper mapper) {
        this.base = base;
        this.discoveryEnabled = discoveryEnabled;
        this.token = token;
        this.discovery = discovery;
        this.mapper = mapper;
    }

    void require(CoachRunPermission expected) {
        try {
            URI origin = base;
            if (discoveryEnabled) {
                var service = discovery.choose("oj-coach");
                if (service == null) throw unavailable();
                origin = service.getUri();
            }
            if (token.isBlank() || !Set.of("http","https").contains(origin.getScheme()) || origin.getHost() == null
                    || origin.getUserInfo() != null || origin.getRawQuery() != null || origin.getFragment() != null
                    || !(origin.getPath().isEmpty() || "/".equals(origin.getPath()))) throw unavailable();
            var request = HttpRequest.newBuilder(origin.resolve("/internal/coach/runs/" + expected.taskId() + "/permission"))
                    .timeout(Duration.ofSeconds(3)).header(ServiceHeaders.INTERNAL_CALLER,"oj-problem")
                    .header(ServiceHeaders.INTERNAL_TOKEN,token).header(ServiceHeaders.REQUEST_ID,ServiceHeaders.currentRequestId())
                    .header("Cache-Control","no-store").header("Accept","application/json").GET().build();
            var future = client.sendAsync(request, info -> new LimitedHttpBodySubscriber(4096));
            try {
                var response = future.get(3, TimeUnit.SECONDS);
                if (response.statusCode() == 403 || response.statusCode() == 404) throw denied();
                if (response.statusCode() != 200 || !MediaType.parseMediaType(response.headers()
                        .firstValue("Content-Type").orElse("")).isCompatibleWith(MediaType.APPLICATION_JSON)) throw unavailable();
                var envelope = mapper.readTree(response.body());
                if (!envelope.path("code").isInt() || envelope.path("code").asInt() != 200 || !envelope.path("data").isObject())
                    throw unavailable();
                var permission = mapper.readerFor(CoachRunPermission.class)
                        .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).readValue(envelope.get("data"));
                if (!expected.equals(permission)) throw denied();
            } finally {
                if (!future.isDone()) future.cancel(true);
            }
        } catch (BusinessException error) {
            throw error;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception failure) {
            throw unavailable();
        }
    }

    private static BusinessException unavailable() { return new BusinessException(503, "COACH_PERMISSION_UNAVAILABLE"); }
    private static BusinessException denied() { return new BusinessException(403, "COACH_RUN_DENIED"); }
}
