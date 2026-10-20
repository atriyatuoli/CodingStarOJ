package com.example.gateway;

import com.example.common.http.ServiceHeaders;
import com.example.common.properties.GatewayForwardingProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.stream.Collectors;

@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class GatewayBoundaryFilter implements WebFilter {
    private final GatewayForwardingProperties properties;

    public GatewayBoundaryFilter(GatewayForwardingProperties properties) {
        Assert.hasText(properties.getForwardingToken(), "GATEWAY_FORWARDING_TOKEN must be configured");
        this.properties = properties;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        var values = exchange.getRequest().getHeaders().get(ServiceHeaders.REQUEST_ID);
        String requestId = ServiceHeaders.requestId(values != null && values.size() == 1 ? values.getFirst() : null);
        exchange.getAttributes().put(ServiceHeaders.REQUEST_ID, requestId);
        var request = exchange.getRequest().mutate().headers(headers -> {
            headers.headerNames().stream().filter(ServiceHeaders::isReservedAtPublicEntry)
                    .toList().forEach(headers::remove);
            headers.set(ServiceHeaders.REQUEST_ID, requestId);
            var peer = exchange.getRequest().getRemoteAddress();
            if (peer != null && peer.getAddress() != null) {
                headers.set(ServiceHeaders.GATEWAY_CLIENT_IP, peer.getAddress().getHostAddress());
                headers.set(ServiceHeaders.GATEWAY_TOKEN, properties.getForwardingToken());
            }
        }).build();
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set(ServiceHeaders.REQUEST_ID, requestId);
            return Mono.empty();
        });
        String path = StringUtils.cleanPath(request.getPath().elements().stream()
                .map(element -> element instanceof PathContainer.PathSegment segment
                        ? segment.valueToMatch() : element.value())
                .collect(Collectors.joining()));
        if (path.equals("/internal") || path.startsWith("/internal/")
                || path.equals("/api/internal") || path.startsWith("/api/internal/")) {
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
        }
        return chain.filter(exchange.mutate().request(request).build()).doFinally(signal ->
                log.info("requestId={} method={} path={} status={}", requestId, request.getMethod(),
                        request.getPath().value(), exchange.getResponse().getStatusCode()));
    }
}
