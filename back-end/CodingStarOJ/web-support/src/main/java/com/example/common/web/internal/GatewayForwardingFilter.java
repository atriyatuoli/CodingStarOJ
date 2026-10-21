package com.example.common.web.internal;

import cn.hutool.core.lang.Validator;
import com.example.common.http.ServiceHeaders;
import com.example.common.properties.GatewayForwardingProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;

/** Only the configured gateway may supply the address used by the existing login rate limiter. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class GatewayForwardingFilter extends OncePerRequestFilter {
    private final GatewayForwardingProperties properties;
    private final ForwardedHeaderFilter removeOnly = new ForwardedHeaderFilter();

    public GatewayForwardingFilter(GatewayForwardingProperties properties) {
        this.properties = properties;
        removeOnly.setRemoveOnly(true);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var tokens = Collections.list(request.getHeaders(ServiceHeaders.GATEWAY_TOKEN));
        var addresses = Collections.list(request.getHeaders(ServiceHeaders.GATEWAY_CLIENT_IP));
        String address = addresses.size() == 1 ? addresses.getFirst() : null;
        String expected = properties.getForwardingToken();
        boolean authenticated = expected != null && !expected.isBlank() && tokens.size() == 1
                && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        tokens.getFirst().getBytes(StandardCharsets.UTF_8))
                && (Validator.isIpv4(address) || Validator.isIpv6(address));
        HttpServletRequest source = authenticated ? new HttpServletRequestWrapper(request) {
            @Override public String getRemoteAddr() { return address; }
            @Override public String getRemoteHost() { return address; }
        } : request;
        removeOnly.doFilter(source, response, chain);
    }
}
