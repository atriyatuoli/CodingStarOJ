package com.example.gateway;

import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.concurrent.TimeoutException;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

/** Keep gateway-generated failures in the shared public Result envelope. */
@Slf4j
@Component
@Order(-2)
@RequiredArgsConstructor
public class GatewayExceptionHandler implements WebExceptionHandler {
    private final ObjectMapper mapper;

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(error);
        }
        HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ResponseStatusException responseStatus) {
                status = HttpStatus.resolve(responseStatus.getStatusCode().value());
                if (status == null) status = HttpStatus.INTERNAL_SERVER_ERROR;
                break;
            }
            if (cause instanceof TimeoutException || cause instanceof io.netty.handler.timeout.TimeoutException) {
                status = HttpStatus.GATEWAY_TIMEOUT;
                break;
            }
            if (cause instanceof IOException) {
                status = HttpStatus.SERVICE_UNAVAILABLE;
                break;
            }
        }
        Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
        String dependency = switch (route == null ? "" : route.getId()) {
            case "user-api" -> "User service";
            case "problem-api" -> "Problem service";
            case "contest-api" -> "Contest service";
            case "submission-api" -> "Submission service";
            default -> "Business service";
        };
        String message = switch (status) {
            case SERVICE_UNAVAILABLE -> dependency + " unavailable";
            case GATEWAY_TIMEOUT -> dependency + " response timed out";
            default -> status.getReasonPhrase();
        };
        String requestId = exchange.getAttribute(ServiceHeaders.REQUEST_ID);
        log.warn("http.gateway.failed requestId={} method={} route={} status={}", requestId, exchange.getRequest().getMethod(),
                route == null ? "LOCAL" : route.getId(), status.value());
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body = mapper.writeValueAsBytes(Result.fail(status.value(), message));
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }
}
