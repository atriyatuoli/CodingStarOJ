package com.example.common.runtime;

import com.example.common.properties.RuntimeProperties;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.serviceregistry.Registration;
import org.springframework.core.env.Environment;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Endpoint(id = "codingstar")
public class RuntimeEndpoint {
    private final RuntimeProperties properties;
    private final ApplicationAvailability availability;
    private final Environment environment;
    private final ObjectProvider<DiscoveryClient> discovery;
    private final ObjectProvider<Registration> registration;
    private final ObjectProvider<RuntimeDiagnostics> diagnostics;
    private final ObjectProvider<HealthEndpoint> health;

    public RuntimeEndpoint(RuntimeProperties properties, ApplicationAvailability availability, Environment environment,
                           ObjectProvider<DiscoveryClient> discovery, ObjectProvider<Registration> registration,
                           ObjectProvider<RuntimeDiagnostics> diagnostics, ObjectProvider<HealthEndpoint> health) {
        this.properties = properties;
        this.availability = availability;
        this.environment = environment;
        this.discovery = discovery;
        this.registration = registration;
        this.diagnostics = diagnostics;
        this.health = health;
    }

    @ReadOperation
    public Map<String, Object> status(@Nullable String task, @Nullable Boolean identityOnly) {
        if (task != null && !task.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("Invalid task identity");
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("service", environment.getProperty("spring.application.name", "unknown"));
        result.put("instance", properties.getInstanceId());
        result.put("pid", ProcessHandle.current().pid());
        result.put("startedAt", Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime()).toString());
        result.put("liveness", availability.getLivenessState().name());
        result.put("readiness", availability.getReadinessState().name());
        if (Boolean.TRUE.equals(identityOnly)) return result;
        result.put("registration", registrationStatus());
        try {
            var indicator = health.getIfAvailable();
            result.put("dependencies", indicator == null ? "NOT_CHECKED" : indicator.health().getStatus().getCode());
        } catch (RuntimeException unavailable) { result.put("dependencies", "UNAVAILABLE"); }
        var owner = diagnostics.getIfAvailable();
        try {
            result.put("business", owner == null ? Map.of("status", "NOT_CHECKED") : owner.snapshot());
            if (task != null) result.put("task", owner == null ? Map.of("status", "NOT_SUPPORTED") : owner.task(task));
        } catch (RuntimeException unavailable) {
            result.put("business", Map.of("status", "UNAVAILABLE"));
            if (task != null) result.put("task", Map.of("status", "UNAVAILABLE"));
        }
        return result;
    }

    private Map<String, String> registrationStatus() {
        if (!environment.getProperty("spring.cloud.nacos.discovery.enabled", Boolean.class, false)) {
            return Map.of("state", "DISABLED");
        }
        try {
            var self = registration.getIfAvailable();
            var client = discovery.getIfAvailable();
            if (self == null || client == null) return Map.of("state", "UNKNOWN");
            boolean found = client.getInstances(self.getServiceId()).stream()
                    .anyMatch(instance -> instance.getHost().equals(self.getHost()) && instance.getPort() == self.getPort());
            return Map.of("state", found ? "DISCOVERED" : "NOT_FOUND");
        } catch (RuntimeException unavailable) {
            return Map.of("state", "UNAVAILABLE");
        }
    }
}
