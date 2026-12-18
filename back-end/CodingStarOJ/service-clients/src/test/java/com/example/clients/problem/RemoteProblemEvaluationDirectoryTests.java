package com.example.clients.problem;

import com.example.common.exception.BusinessException;
import com.example.common.properties.ProblemServiceProperties;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class RemoteProblemEvaluationDirectoryTests {
    private HttpServer server;
    private RemoteProblemEvaluationDirectory directory;
    private Object response;

    @BeforeEach void setUp() throws Exception {
        var mapper = JsonMapper.builderWithJackson2Defaults().build();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            assertThat(exchange.getRequestHeaders().getFirst("X-Internal-Token")).isEqualTo("fixture-core-token");
            byte[] bytes = mapper.writeValueAsBytes(Map.of("code",200,"data",response));
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,bytes.length);
            try (var output=exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        var properties = new ProblemServiceProperties();
        properties.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());
        properties.setToken("fixture-core-token");
        directory = new RemoteProblemEvaluationDirectory(properties,mapper,mock(LoadBalancerClient.class));
    }

    @AfterEach void tearDown() { server.stop(0); }

    @Test
    void controlledProblemFactsKeepTheRequestedIdentityAndRejectWrongScope() {
        response = new ProblemFactsVO(7L,"a-plus-b",false,"PUBLISHED",List.of(Language.CPP17),true);
        assertThat(directory.getFacts("a-plus-b").problemId()).isEqualTo(7L);
        response = new ProblemFactsVO(8L,"other",false,"PUBLISHED",List.of(Language.CPP17),true);
        assertThatThrownBy(() -> directory.getFacts("a-plus-b"))
                .isInstanceOf(BusinessException.class).hasMessage("PROBLEM_FACTS_UNAVAILABLE");
    }

    @Test
    void readsOriginalSchemaBytesAndPreservesTheirHash() throws Exception {
        String original = """
                {"schemaVersion":1,"problem":{"problemId":7,"problemKey":"sum","archived":false,"publicationStatus":"PUBLISHED","supportedLanguages":["CPP17"],"referenceSolutionReady":true},"timeLimitMs":1234,"memoryLimitMb":128,"comparisonPolicy":"lines-trailing-whitespace-v1","referenceSolutions":[],"cases":[]}""";
        var mapper = JsonMapper.builderWithJackson2Defaults().build();
        String version = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(original.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        response = Map.of("evaluationVersion", version, "createdAt", "2026-10-24T12:00:00",
                "changeSequence", 0, "data", mapper.readTree(original));
        var data = directory.getEvaluation(version).data();
        assertThat(data.limitsFor(Language.CPP17).timeLimitMs()).isEqualTo(1234);
        assertThat(mapper.writeValueAsString(data)).isEqualTo(original);
    }

    @Test
    void largeFixedSnapshotsRetainTheirHashAndTamperedDataIsRejected() throws Exception {
        var mapper = JsonMapper.builderWithJackson2Defaults().build();
        var facts = new ProblemFactsVO(7L,"a-plus-b",false,"PUBLISHED",List.of(Language.CPP17),true);
        var data = new ProblemEvaluationDataVO(1,facts,1000,256,ProblemEvaluationDataVO.COMPARISON_POLICY,
                List.of(),List.of(new ProblemEvaluationDataVO.Case(1,"x".repeat(17*1024*1024),"1",false)));
        String version = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(mapper.writeValueAsBytes(data)));
        response = new ProblemEvaluationVO(version,java.time.LocalDateTime.of(2026,10,24,12,0),data);
        assertThat(directory.getEvaluation(version).data().cases().getFirst().inputData()).hasSize(17*1024*1024);
        response = new ProblemEvaluationVO(version,java.time.LocalDateTime.of(2026,10,24,12,0),
                new ProblemEvaluationDataVO(1,facts,1000,256,ProblemEvaluationDataVO.COMPARISON_POLICY,
                        List.of(),List.of(new ProblemEvaluationDataVO.Case(1,"changed","1",false))));
        assertThatThrownBy(() -> directory.getEvaluation(version)).isInstanceOf(BusinessException.class);
    }
}
