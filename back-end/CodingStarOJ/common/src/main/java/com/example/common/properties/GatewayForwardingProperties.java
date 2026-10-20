package com.example.common.properties;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Authenticates source-address forwarding only, without granting a user or service identity. */
@Data
@ConfigurationProperties(prefix = "service.gateway")
public class GatewayForwardingProperties {
    @ToString.Exclude
    private String forwardingToken = "";
}
