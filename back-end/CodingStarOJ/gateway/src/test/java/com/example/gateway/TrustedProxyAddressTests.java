package com.example.gateway;

import com.example.common.properties.GatewayForwardingProperties;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TrustedProxyAddressTests {
    @Test
    void onlyOneNumericAddressFromTheConfiguredPeerIsAccepted() {
        var config = new GatewayForwardingProperties();
        config.setForwardingToken("fixture");
        config.setTrustedProxyAddresses(Set.of("192.0.2.1"));
        var filter = new GatewayBoundaryFilter(config, null);
        assertThat(filter.clientAddress("192.0.2.1", List.of("198.51.100.2"))).isEqualTo("198.51.100.2");
        assertThat(filter.clientAddress("192.0.2.2", List.of("198.51.100.2"))).isEqualTo("192.0.2.2");
        assertThat(filter.clientAddress("192.0.2.1", List.of("invalid"))).isEqualTo("192.0.2.1");
        assertThat(filter.clientAddress("192.0.2.1", List.of("192.0.2.3", "192.0.2.4"))).isEqualTo("192.0.2.1");
    }
}
