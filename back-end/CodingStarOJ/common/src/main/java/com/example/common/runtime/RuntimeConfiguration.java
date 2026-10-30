package com.example.common.runtime;

import com.example.common.properties.RuntimeProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.serviceregistry.Registration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RuntimeProperties.class)
@Import(RuntimeAccessFilter.class)
public class RuntimeConfiguration {
    @Bean RuntimeAccess runtimeAccess(RuntimeProperties properties) { return new RuntimeAccess(properties); }

    @Bean
    @ConditionalOnProperty(name = "runtime.enabled", havingValue = "true")
    RuntimeEndpoint runtimeEndpoint(RuntimeProperties properties, ApplicationAvailability availability, Environment environment,
                                    ObjectProvider<DiscoveryClient> discovery, ObjectProvider<Registration> registration,
                                    ObjectProvider<RuntimeDiagnostics> diagnostics, ObjectProvider<HealthEndpoint> health) {
        return new RuntimeEndpoint(properties, availability, environment, discovery, registration, diagnostics, health);
    }
}
