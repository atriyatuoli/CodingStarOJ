package com.example.coach;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;

class CoachRemoteHttpTests {
    @Test
    void modelCallUsesCoachIdentityAndChecksResponseCorrelation() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/coach/step", exchange -> {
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
            settings.setAgentToken("other");
            assertThatThrownBy(() -> client.step("abc",input)).isInstanceOf(com.example.common.exception.BusinessException.class);
        } finally { server.stop(0); }
    }
}
