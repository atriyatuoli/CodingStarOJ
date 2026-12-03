package com.example.gateway;

import com.example.common.http.ServiceHeaders;
import com.example.common.properties.GatewayForwardingProperties;
import com.example.common.runtime.RuntimeAccess;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.Route;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;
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
    private final RuntimeAccess runtime;
    @Value("${RUNTIME_INSTANCE_ID:unmanaged}") private String instance;

    public GatewayBoundaryFilter(GatewayForwardingProperties properties, RuntimeAccess runtime) {
        Assert.hasText(properties.getForwardingToken(), "GATEWAY_FORWARDING_TOKEN must be configured");
        this.properties = properties;
        this.runtime = runtime;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        long started = System.nanoTime();
        var values = exchange.getRequest().getHeaders().get(ServiceHeaders.REQUEST_ID);
        String requestId = ServiceHeaders.requestId(values != null && values.size() == 1 ? values.getFirst() : null);
        exchange.getAttributes().put(ServiceHeaders.REQUEST_ID, requestId);
        String operationPath = StringUtils.cleanPath(exchange.getRequest().getPath().elements().stream()
                .map(element -> element instanceof PathContainer.PathSegment segment ? segment.valueToMatch() : element.value())
                .collect(Collectors.joining()));
        if (RuntimeAccess.management(operationPath) && !RuntimeAccess.health(operationPath, exchange.getRequest().getMethod().name())) {
            var peer = exchange.getRequest().getRemoteAddress();
            boolean local = peer != null && peer.getAddress() != null && peer.getAddress().isLoopbackAddress();
            if (!RuntimeAccess.operatorPath(operationPath, exchange.getRequest().getMethod().name())
                    || !runtime.authorized(local, exchange.getRequest().getHeaders().get(RuntimeAccess.TOKEN_HEADER))) {
                return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
            }
            if (operationPath.equals("/actuator/shutdown") && !runtime.matchesInstance(exchange.getRequest().getHeaders().getFirst(RuntimeAccess.INSTANCE_HEADER))) {
                return Mono.error(new ResponseStatusException(HttpStatus.CONFLICT));
            }
            return chain.filter(exchange);
        }
        var request = exchange.getRequest().mutate().headers(headers -> {
            headers.headerNames().stream().filter(ServiceHeaders::isReservedAtPublicEntry)
                    .toList().forEach(headers::remove);
            headers.set(ServiceHeaders.REQUEST_ID, requestId);
            var peer = exchange.getRequest().getRemoteAddress();
            if (peer != null && peer.getAddress() != null) {
                headers.set(ServiceHeaders.GATEWAY_CLIENT_IP, clientAddress(peer.getAddress().getHostAddress(),
                        exchange.getRequest().getHeaders().get("X-Real-IP")));
                headers.set(ServiceHeaders.GATEWAY_TOKEN, properties.getForwardingToken());
            }
        }).build();
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set(ServiceHeaders.REQUEST_ID, requestId);
            return Mono.empty();
        });
        String path = operationPath;
        if (path.equals("/internal") || path.startsWith("/internal/")
                || path.equals("/api/internal") || path.startsWith("/api/internal/")) {
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
        }
        return chain.filter(exchange.mutate().request(request).build()).doFinally(signal -> {
            Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
            log.info("http.gateway requestId={} instance={} method={} route={} status={} durationMs={}", requestId,
                    instance, request.getMethod(), route == null ? "LOCAL" : route.getId(),
                    exchange.getResponse().getStatusCode(), java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        });
    }
    String clientAddress(String peer, java.util.List<String> addresses) {
        if (!properties.getTrustedProxyAddresses().contains(peer) || addresses == null || addresses.size() != 1) {
            return peer;
        }
        String address = addresses.getFirst();
        if (io.netty.util.NetUtil.isValidIpV4Address(address)) return address;
        if (address.indexOf('%') < 0 && !address.startsWith("[") && io.netty.util.NetUtil.isValidIpV6Address(address)) {
            return io.netty.util.NetUtil.bytesToIpAddress(io.netty.util.NetUtil.createByteArrayFromIpAddressString(address));
        }
        return peer;
    }
}
