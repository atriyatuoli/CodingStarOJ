package com.example.coach;

import com.example.coach.client.CoachHttpClient;
import com.example.coach.client.CoachRemote;
import com.example.coach.config.CoachSettings;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;

class CoachRemoteHttpTests {
    @Test
    void verificationCarriesTheClaimedTaskAndBoundInputUnderCoachCredentials() throws Exception {
        String task = java.util.UUID.randomUUID().toString();
        var mapper = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/coach/problems/7/verify", exchange -> {
            var body = mapper.readTree(exchange.getRequestBody());
            boolean valid = "POST".equals(exchange.getRequestMethod())
                    && "oj-coach".equals(exchange.getRequestHeaders().getFirst("X-Internal-Caller"))
                    && "fixture-coach".equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"))
                    && task.equals(body.path("taskId").asString()) && body.path("submissionId").asLong() == 11
                    && body.path("userId").asLong() == 5 && "2 3".equals(body.path("input").asString());
            byte[] result = """
                    {"code":200,"data":{"actualOutput":"2","expectedOutput":"5","verified":true,"message":"different"}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(valid ? 200 : 403,result.length);
            try (var output = exchange.getResponseBody()) { output.write(result); }
        });
        server.start();
        try {
            var settings = new CoachSettings();
            settings.setProblemUrl("http://127.0.0.1:" + server.getAddress().getPort());
            settings.setToken("fixture-coach");
            var remote = new CoachHttpClient(settings,mapper,null);
            assertThat(remote.verify(task,7,11,5,"2 3").verified()).isTrue();
        } finally { server.stop(0); }
    }

    @Test
    void assignmentDecisionRequiresAnAuthenticatedBooleanAndIsNeverCached() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var decision = new java.util.concurrent.atomic.AtomicReference<>("true");
        server.createContext("/internal/assignments/restriction", exchange -> {
            boolean valid = "oj-coach".equals(exchange.getRequestHeaders().getFirst("X-Internal-Caller"))
                    && "fixture".equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"))
                    && "userId=4&problemId=9".equals(exchange.getRequestURI().getQuery());
            byte[] body = ("{\"code\":200,\"data\":" + decision.get() + "}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(valid ? 200 : 401,body.length);
            try (var output=exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        try {
            var settings = new CoachSettings();
            settings.setToken("fixture");
            settings.setAssignmentUrl("http://127.0.0.1:" + server.getAddress().getPort());
            var client = new CoachHttpClient(settings,new ObjectMapper(),null);
            assertThat(client.restricted(4,9)).isTrue();
            decision.set("false");
            assertThat(client.restricted(4,9)).isFalse();
            for (String invalid : java.util.List.of("null", "\"false\"", "0", "{}")) {
                decision.set(invalid);
                assertThatThrownBy(() -> client.restricted(4,9)).isInstanceOf(com.example.common.exception.BusinessException.class);
            }
            settings.setToken("wrong");
            assertThatThrownBy(() -> client.restricted(4,9)).isInstanceOf(com.example.common.exception.BusinessException.class);
        } finally { server.stop(0); }
    }

    @Test
    void modelCallUsesCoachIdentityAndChecksResponseCorrelation() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        server.createContext("/v1/coach/", exchange -> {
            requests.add(exchange.getRequestHeaders().getFirst("X-AI-Request"));
            boolean correct = "coach_abc".equals(exchange.getRequestHeaders().getFirst("X-AI-Task"))
                    && "private".equals(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
            byte[] body = "{\"message\":\"检查边界\",\"candidateInput\":null}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            if (correct) exchange.getRequestHeaders().forEach((key, values) -> {
                if (key.regionMatches(true,0,"X-AI-",0,5)) exchange.getResponseHeaders().put(key,values);
            });
            exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var settings = new CoachSettings();
            settings.setAgentToken("private");
            settings.setAgentUrl("http://127.0.0.1:" + server.getAddress().getPort());
            var client = new CoachHttpClient(settings,new ObjectMapper(), null);
            var input = new CoachRemote.Step("DIAGNOSE","statement","code","CPP",null,null,null,null);
            assertThat(client.step("abc",input).message()).isEqualTo("检查边界");
            client.step("abc",input);
            var chat = new CoachRemote.ChatRequest("why",null,null,null,java.util.List.of());
            client.chat("abc",chat);
            client.chat("abc",chat);
            var keys = java.util.List.copyOf(requests);
            assertThat(keys.get(0)).isEqualTo(keys.get(1)).isNotEqualTo(keys.get(2));
            assertThat(keys.get(2)).isEqualTo(keys.get(3));
            settings.setAgentToken("other");
            assertThatThrownBy(() -> client.step("abc",input)).isInstanceOf(com.example.common.exception.BusinessException.class);
        } finally { server.stop(0); }
    }
}
