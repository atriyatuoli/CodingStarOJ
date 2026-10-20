package com.example.gateway;

import com.example.common.http.ServiceHeaders;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class GatewayBoundaryFilter implements WebFilter {
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        var values = exchange.getRequest().getHeaders().get(ServiceHeaders.REQUEST_ID);
        String requestId = ServiceHeaders.requestId(values != null && values.size() == 1 ? values.getFirst() : null);
        exchange.getAttributes().put(ServiceHeaders.REQUEST_ID, requestId);
        var request = exchange.getRequest().mutate().headers(headers -> {
            headers.headerNames().stream().filter(ServiceHeaders::isReservedAtPublicEntry)
                    .toList().forEach(headers::remove);
            headers.set(ServiceHeaders.REQUEST_ID, requestId);
        }).build();
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set(ServiceHeaders.REQUEST_ID, requestId);
            return Mono.empty();
        });
        String path = StringUtils.cleanPath(request.getURI().getPath());
        if (path.equals("/internal") || path.startsWith("/internal/")
                || path.equals("/api/internal") || path.startsWith("/api/internal/")) {
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
        }
        return chain.filter(exchange.mutate().request(request).build()).doFinally(signal ->
                log.info("requestId={} method={} path={} status={}", requestId, request.getMethod(),
                        request.getPath().value(), exchange.getResponse().getStatusCode()));
    }
}
