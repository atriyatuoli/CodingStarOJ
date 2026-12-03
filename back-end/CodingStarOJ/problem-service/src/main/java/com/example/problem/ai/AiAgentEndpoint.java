package com.example.problem.ai;

import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;

import java.net.URI;
import java.util.Locale;

/** Select once per call. An uncertain generation request is never retried on another instance. */
final class AiAgentEndpoint {
    private final AiGenerationProperties properties;
    private final LoadBalancerClient loadBalancer;

    AiAgentEndpoint(AiGenerationProperties properties, LoadBalancerClient loadBalancer) {
        this.properties = properties;
        this.loadBalancer = loadBalancer;
    }

    URI origin() {
        URI uri;
        if (properties.isAgentDiscoveryEnabled()) {
            String serviceId = properties.getAgentServiceId();
            if (serviceId == null || !serviceId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
                throw new IllegalArgumentException("AI agent service ID is invalid");
            }
            var instance = loadBalancer == null ? null : loadBalancer.choose(serviceId);
            if (instance == null) throw new AiAgentCallException(503, "No healthy AI agent instance is available", AiAgentCallException.Outcome.NOT_ACCEPTED);
            uri = instance.getUri();
        } else {
            String base = properties.getAgentBaseUrl();
            if (base == null || base.isBlank()) throw new IllegalArgumentException("AI agent endpoint is blank");
            uri = URI.create(base.trim());
        }
        String scheme = uri == null || uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (uri == null || (!"http".equals(scheme) && !"https".equals(scheme))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || (!uri.getPath().isEmpty() && !uri.getPath().equals("/"))) {
            throw new IllegalArgumentException("AI agent endpoint must be an HTTP(S) origin without credentials");
        }
        return uri;
    }

    URI uri(String route) {
        return origin().resolve("/" + route);
    }
}
