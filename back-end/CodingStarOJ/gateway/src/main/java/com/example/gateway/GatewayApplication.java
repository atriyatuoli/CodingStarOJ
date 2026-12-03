package com.example.gateway;

import com.example.common.properties.GatewayForwardingProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import com.example.common.runtime.RuntimeConfiguration;

@SpringBootApplication
@Import(RuntimeConfiguration.class)
@EnableConfigurationProperties(GatewayForwardingProperties.class)
public class GatewayApplication {
    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
