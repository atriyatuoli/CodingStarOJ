package com.example.clients.problem;

import com.example.common.properties.ProblemServiceProperties;
import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.vo.ProblemUseReceipt;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RemoteProblemUseDirectoryTests {
    @Test
    void readsTheAuthenticatedEvaluationBarrierAndRejectsAnInvalidReceipt() throws Exception {
        var json=JsonMapper.builderWithJackson2Defaults().build();
        var response=new java.util.concurrent.atomic.AtomicReference<>(new com.example.pojo.vo.ProblemEvaluationBarrierVO(5,1));
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/internal/v1/problem-uses/9/evaluation-barrier",exchange -> {
            assertThat(exchange.getRequestMethod()).isEqualTo("GET");
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Caller")).isEqualTo("oj-contest");
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Token")).isEqualTo("fixture-token");
            byte[] body=json.writeValueAsBytes(com.example.common.result.Result.success(response.get()));
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            var properties=new ProblemServiceProperties();
            properties.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());
            properties.setCallerId("oj-contest"); properties.setToken("fixture-token");
            var client=new RemoteProblemUseDirectory(properties,json,null);
            assertThat(client.evaluationBarrier(9L)).isEqualTo(response.get());
            response.set(new com.example.pojo.vo.ProblemEvaluationBarrierVO(-1,1));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.evaluationBarrier(9L))
                    .isInstanceOf(com.example.common.exception.BusinessException.class);
        } finally { server.stop(0); }
    }

    @Test
    void explicitReplaysKeepTheOperationIdentityAcrossTheAuthenticatedHttpBoundary() throws Exception {
        var json = JsonMapper.builderWithJackson2Defaults().build();
        List<String> bodies = new ArrayList<>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String id = "00000000-0000-0000-0000-000000000001";
        server.createContext("/internal/v1/problem-uses/9/prepare", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Caller")).isEqualTo("oj-contest");
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Token")).isEqualTo("fixture-token");
            bodies.add(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            byte[] body = json.writeValueAsBytes(com.example.common.result.Result.success(
                    new ProblemUseReceipt(id,3,ProblemUseReceipt.Outcome.PREPARED,null)));
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            var properties = new ProblemServiceProperties();
            properties.setCallerId("oj-contest"); properties.setToken("fixture-token");
            properties.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());
            var client = new RemoteProblemUseDirectory(properties,json,null);
            var command = new ProblemUseCommand(id,3,"PUBLISHED",LocalDateTime.of(2026,11,1,12,0),
                    ProblemUseCommand.Requirement.PUBLISHABLE,false,List.of(7L));
            assertThat(client.prepare(9L,command).outcome()).isEqualTo(ProblemUseReceipt.Outcome.PREPARED);
            assertThat(client.prepare(9L,command).operationId()).isEqualTo(id);
            assertThat(bodies).hasSize(2); assertThat(bodies.get(0)).isEqualTo(bodies.get(1));
        } finally { server.stop(0); }
    }
}
