package com.example.clients.problem;

import com.example.common.exception.BusinessException;
import com.example.common.http.LimitedHttpBodySubscriber;
import com.example.common.http.ServiceHeaders;
import com.example.common.properties.ProblemServiceProperties;
import com.example.pojo.vo.ProblemEvaluationVO;
import tools.jackson.databind.node.ObjectNode;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.MediaType;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Shared problem transport: one selected owner, bounded complete body, no redirects or retries. */
final class ProblemHttpTransport {
    private final ProblemServiceProperties properties;
    private final ObjectMapper mapper;
    private final LoadBalancerClient loadBalancer;
    private final HttpClient client;

    ProblemHttpTransport(ProblemServiceProperties properties, ObjectMapper mapper, LoadBalancerClient loadBalancer) {
        org.springframework.util.Assert.isTrue(properties.getTimeoutMs() >= 100 && properties.getTimeoutMs() <= 300000,
                "Problem timeout must be between 100 and 300000 ms");
        org.springframework.util.Assert.isTrue(properties.getMaxMessageBytes() >= 1024 && properties.getMaxMessageBytes() <= 256 * 1024 * 1024,
                "Problem byte limit must be between 1 KiB and 256 MiB");
        this.properties = properties;
        this.mapper = mapper;
        this.loadBalancer = loadBalancer;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    <T> T exchange(String path, boolean post, Object payload, Class<T> type) {
        try {
            var builder = HttpRequest.newBuilder(origin().resolve(path)).timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header(ServiceHeaders.INTERNAL_CALLER, properties.getCallerId())
                    .header(ServiceHeaders.INTERNAL_TOKEN, properties.getToken())
                    .header(ServiceHeaders.REQUEST_ID, ServiceHeaders.currentRequestId()).header("Accept", "application/json");
            var body = payload == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload));
            if (payload != null) builder.header("Content-Type", "application/json");
            var request = (post ? builder.POST(body) : builder.GET()).build();
            var future = client.sendAsync(request, info -> new LimitedHttpBodySubscriber(properties.getMaxMessageBytes()));
            try {
                var response = future.get(properties.getTimeoutMs(), TimeUnit.MILLISECONDS);
                if (!MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElse(""))
                        .isCompatibleWith(MediaType.APPLICATION_JSON)) throw unavailable();
                var result = mapper.readTree(response.body());
                int status = response.statusCode();
                if (result == null || !result.path("code").isInt() || result.path("code").asInt() != status) throw unavailable();
                if (status == 404 && Set.of("PROBLEM_NOT_FOUND", "EVALUATION_NOT_FOUND").contains(result.path("message").asText())) {
                    throw new BusinessException(404, result.path("message").asText());
                }
                if (status != 200 || !result.hasNonNull("data")) throw unavailable();
                var data = result.get("data");
                // The strict reader still requires every other creator property of historical records.
                if (type == ProblemEvaluationVO.class && data.path("data") instanceof ObjectNode snapshot
                        && snapshot.path("schemaVersion").asInt() == 1 && !snapshot.has("languageLimits")) {
                    snapshot.putNull("languageLimits");
                }
                return mapper.readerFor(type).with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(data);
            } finally { if (!future.isDone()) future.cancel(true); }
        } catch (BusinessException ex) { throw ex;
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw unavailable();
        } catch (Exception ex) { throw unavailable(); }
    }

    private URI origin() {
        URI uri;
        if (properties.isDiscoveryEnabled()) {
            var instance = loadBalancer.choose(properties.getServiceId());
            if (instance == null) throw unavailable();
            uri = instance.getUri();
        } else uri = URI.create(properties.getBaseUrl());
        if (properties.getToken() == null || properties.getToken().isBlank()
                || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getFragment() != null || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) throw unavailable();
        return uri;
    }

    static BusinessException unavailable() { return new BusinessException(503, "PROBLEM_FACTS_UNAVAILABLE"); }
}
