package com.example.problem.ai;

import com.example.problem.ai.AiProblemGenerationAgentClient;

import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.CreateAiProblemGenerationDTO;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.client.DefaultServiceInstance;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiProblemGenerationAgentClientTests {
    @Test
    void onlySafeReviewTargetsReachTeacherEvents() {
        var rows = new tools.jackson.databind.ObjectMapper().readTree("""
                [{"eventIndex":1,"stage":"review","status":"CHANGES_REQUESTED",
                  "startedMs":1797000000000,"durationMs":12,
                  "repairTargets":["TEST_CASES","CORRECTNESS_EVIDENCE","PRIVATE","TEST_CASES"],"issues":["PRIVATE"]}]
                """);
        var event = ProblemStage.batch(rows).getFirst().view(1,1);
        assertThat(event.repairTargets()).containsExactly("TEST_CASES","CORRECTNESS_EVIDENCE");
        assertThat(event.toString()).doesNotContain("PRIVATE");
    }
    @Test
    void reviewContractRejectsConflictingVerdictsAndOversizedIssues() {
        var json = new tools.jackson.databind.ObjectMapper();
        var node = json.createObjectNode().put("approved",false).put("repairGuidance","Fix tests");
        node.putArray("issues").add("x".repeat(1000));
        node.putArray("repairTargets").add("TEST_CASES");
        assertThat(AiProblemGenerationAgentClient.parseVerdict(node).approved()).isFalse();
        node.put("approved",true);
        assertThatThrownBy(() -> AiProblemGenerationAgentClient.parseVerdict(node)).isInstanceOf(BusinessException.class);
        node.put("approved",false).putArray("issues").add("x".repeat(1001));
        assertThatThrownBy(() -> AiProblemGenerationAgentClient.parseVerdict(node)).isInstanceOf(BusinessException.class);
    }

    @Test
    void readinessDoesNotInvokeThePaidModelProbe() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var modelCalls = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/ready", exchange -> {
            byte[] body = "{\"status\":\"ok\",\"ready\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/v1/ai/health", exchange -> {
            modelCalls.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            var properties = new AiGenerationProperties();
            properties.setAgentBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.setAgentToken("fixture-agent-token");
            new AiProblemGenerationAgentClient(properties, objectMapper).requireReady();
            assertThat(modelCalls).hasValue(0);
        } finally { server.stop(0); }
    }
    private final ObjectMapper objectMapper = JsonMapper.builderWithJackson2Defaults().build();

    @Test
    void discoveredAgentPreservesGenerationRepairAndModelProbeContracts() throws IOException {
        StubServer stub = startSuccessfulServer(validPackageResponse());
        StubServer trap = startServer("{\"error\":\"fixed address must not be used\"}");
        try {
            stub.server().createContext("/ready", exchange -> {
                byte[] body = "{\"status\":\"ok\",\"ready\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            stub.server().createContext("/v1/ai/health", exchange -> {
                try {
                    assertThat(exchange.getRequestHeaders().getFirst("X-Agent-Token")).isEqualTo("test-agent-token");
                    byte[] response = "{\"status\":\"ok\",\"ready\":true}".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                } finally {
                    exchange.close();
                }
            });
            AiGenerationProperties properties = new AiGenerationProperties();
            properties.setAgentDiscoveryEnabled(true);
            properties.setAgentBaseUrl("http://127.0.0.1:" + trap.server().getAddress().getPort());
            properties.setAgentToken("test-agent-token");
            LoadBalancerClient discovery = mock(LoadBalancerClient.class);
            when(discovery.choose("oj-agent")).thenReturn(new DefaultServiceInstance(
                    "agent-a", "oj-agent", "127.0.0.1", stub.server().getAddress().getPort(), false));
            var client = new AiProblemGenerationAgentClient(properties, objectMapper, discovery);

            client.requireReady();
            var original = client.generate(request());
            var repaired = client.repair(request(), original, List.of("Check samples"), "Repair samples", List.of("DRAFT"));

            assertThat(repaired.problem().path("problemKey").asText()).isEqualTo("generated-sample");
            assertThat(stub.agentToken()).hasValue("test-agent-token");
            assertThat(stub.repairBody().get()).contains("Check samples").doesNotContain("expectedOutput", "officialOutput");
            assertThat(trap.agentToken()).hasValue(null);
        } finally {
            stub.server().stop(0);
            trap.server().stop(0);
        }
    }

    @Test
    void discoveryWithoutAnInstanceNeverFallsBackToTheConfiguredAddress() throws IOException {
        StubServer trap = startSuccessfulServer(validPackageResponse());
        try {
            AiGenerationProperties properties = new AiGenerationProperties();
            properties.setAgentDiscoveryEnabled(true);
            properties.setAgentBaseUrl("http://127.0.0.1:" + trap.server().getAddress().getPort());
            properties.setAgentToken("test-agent-token");
            var client = new AiProblemGenerationAgentClient(properties, objectMapper, mock(LoadBalancerClient.class));

            assertThat(client.isHealthy()).isFalse();
            assertThatThrownBy(() -> client.generate(request()))
                    .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(503));
            assertThat(trap.agentToken()).hasValue(null);
        } finally {
            trap.server().stop(0);
        }
    }

    @Test
    void reportsTheAgentsSafeFailureDetailInsteadOfOnlyHttp502() throws IOException {
        StubServer stub = startServer("""
                {"error":"LLM stage problem_draft returned invalid output: problem.problemKey is invalid"}
                """);
        try {
            AiProblemGenerationAgentClient client = newClient(stub);

            assertThatThrownBy(() -> client.generate(request()))
                    .isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getCode()).isEqualTo(502);
                        assertThat(error.getMessage())
                                .contains("HTTP 502")
                                .contains("problem_draft")
                                .contains("problem.problemKey is invalid");
                    });
            assertThat(stub.agentToken()).hasValue("test-agent-token");
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void doesNotExposeAgentErrorsThatLookLikeCredentials() throws IOException {
        StubServer stub = startServer("""
                {"error":"Authorization: Bearer should-never-be-returned"}
                """);
        try {
            AiProblemGenerationAgentClient client = newClient(stub);

            assertThatThrownBy(() -> client.generate(request()))
                    .isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getMessage()).isEqualTo("AI problem generation failed: HTTP 502");
                        assertThat(error.getMessage()).doesNotContain("should-never-be-returned");
                    });
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void rejectsNonCanonicalOutputContractsBeforeMaterialization() throws IOException {
        for (String body : List.of(
                validPackageResponse().replace("\"outputMode\": \"EXACT\"", "\"outputMode\": \"ANY\""),
                validPackageResponse().replace(
                        "Print the one canonical answer.",
                        "If several pairs exist, any valid pair is accepted."
                )
        )) {
            StubServer stub = startSuccessfulServer(body);
            try {
                AiProblemGenerationAgentClient client = newClient(stub);
                assertThatThrownBy(() -> client.generate(request()))
                        .isInstanceOfSatisfying(BusinessException.class, error ->
                                assertThat(error.getCode()).isEqualTo(422));
            } finally {
                stub.server().stop(0);
            }
        }
    }

    @Test
    void requireReadyRejectsAnUnsetAgentToken() {
        AiGenerationProperties properties = new AiGenerationProperties();
        properties.setAgentBaseUrl("http://127.0.0.1:8001");
        properties.setTimeoutSeconds(1);

        AiProblemGenerationAgentClient client =
                new AiProblemGenerationAgentClient(properties, objectMapper);

        assertThatThrownBy(client::requireReady)
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(503);
                    assertThat(error.getMessage()).isEqualTo("AI agent token is not configured");
                });
    }

    @Test
    void requireReadyRejectsAnInvalidAgentEndpointBeforeSendingARequest() {
        AiGenerationProperties properties = new AiGenerationProperties();
        properties.setAgentBaseUrl("ftp://agent.example.test:8001");
        properties.setAgentToken("test-agent-token");
        properties.setTimeoutSeconds(1);

        AiProblemGenerationAgentClient client =
                new AiProblemGenerationAgentClient(properties, objectMapper);

        assertThatThrownBy(client::requireReady)
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(503);
                    assertThat(error.getMessage()).isEqualTo("AI agent endpoint is invalid");
                });
    }

    @Test
    void requireReadyRejectsUnauthorizedAgentHealth() throws IOException {
        StubServer stub = startHealthServer(401, "{\"error\":\"unauthorized\"}");
        try {
            AiProblemGenerationAgentClient client = newClient(stub);

            assertThatThrownBy(client::requireReady)
                    .isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getCode()).isEqualTo(503);
                        assertThat(error.getMessage())
                                .isEqualTo("AI agent is not ready; check the endpoint, token, and LLM provider");
                    });
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void requireReadyRejectsAnAgentThatIsAliveButNotReady() throws IOException {
        StubServer stub = startHealthServer(200, "{\"status\":\"ok\",\"ready\":false}");
        try {
            AiProblemGenerationAgentClient client = newClient(stub);

            assertThatThrownBy(client::requireReady)
                    .isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getCode()).isEqualTo(503);
                        assertThat(error.getMessage())
                                .isEqualTo("AI agent is not ready; check the endpoint, token, and LLM provider");
                    });
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void requireReadyUsesTheConfiguredTokenAndAgentReadinessEndpoint() throws IOException {
        StubServer stub = startReadyServer();
        try {
            AiProblemGenerationAgentClient client = newClient(stub);

            client.requireReady();

            assertThat(stub.agentToken()).hasValue("test-agent-token");
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void sendsCandidateOnlyPackageToTheDedicatedDeterministicRepairEndpoint() throws Exception {
        StubServer stub = startSuccessfulServer(validPackageResponse());
        try {
            AiProblemGenerationAgentClient client = newClient(stub);
            AiProblemGenerationAgentClient.GeneratedPackage original = client.generate(request());

            AiProblemGenerationAgentClient.GeneratedPackage repaired = client.repair(
                    request(),
                    original,
                    List.of("The public sample output disagrees with sandbox execution."),
                    "Repair samples and solutions.",
                    List.of("DRAFT", "SOLUTIONS")
            );

            assertThat(repaired.problem().path("problemKey").asText()).isEqualTo("generated-sample");
            JsonNode sent = objectMapper.readTree(stub.repairBody().get());
            assertThat(sent.path("feedback").path("repairTargets").toString())
                    .isEqualTo("[\"DRAFT\",\"SOLUTIONS\"]");
            assertThat(sent.path("package").has("review")).isFalse();
            assertThat(sent.path("package").has("_meta")).isFalse();
            assertThat(sent.path("package").has("samples")).isFalse();
            assertThat(stub.repairBody().get()).doesNotContain("expectedOutput", "officialOutput");
            assertThat(stub.agentToken()).hasValue("test-agent-token");
        } finally {
            stub.server().stop(0);
        }
    }

    private StubServer startServer(String body) throws IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> repairBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/problems/generate", exchange -> {
            try {
                token.set(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(502, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return new StubServer(server, token, repairBody);
    }

    private StubServer startReadyServer() throws IOException {
        return startHealthServer(200, "{\"status\":\"ok\",\"ready\":true}");
    }

    private StubServer startHealthServer(int status, String body) throws IOException {
        AtomicReference<String> token = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        com.sun.net.httpserver.HttpHandler health = exchange -> {
            try {
                token.set(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
                byte[] response = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        };
        server.createContext("/v1/ai/health", health);
        server.createContext("/ready", health);
        server.start();
        return new StubServer(server, token, new AtomicReference<>());
    }

    private StubServer startSuccessfulServer(String body) throws IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> repairBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/problems/generate", exchange -> {
            try {
                token.set(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.createContext("/v1/problems/repair", exchange -> {
            try {
                token.set(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
                repairBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return new StubServer(server, token, repairBody);
    }

    @Test
    void acceptsPrimaryAndIndependentSolutionsForAllFourLanguages() throws Exception {
        var request = request();
        request.setTargetLanguages(List.of("CPP17", "JAVA21", "C17", "PYTHON3"));
        var root = (tools.jackson.databind.node.ObjectNode) objectMapper.readTree(validPackageResponse());
        var problem = (tools.jackson.databind.node.ObjectNode) root.get("problem");
        problem.set("supportedLanguages", objectMapper.valueToTree(request.getTargetLanguages()));
        var solutions = root.putArray("solutions");
        for (String language : request.getTargetLanguages()) {
            for (String role : List.of("PRIMARY", "INDEPENDENT")) {
                solutions.addObject().put("language", language).put("role", role)
                        .put("sourceCode", language + role).put("explanation", role);
            }
        }
        StubServer stub = startSuccessfulServer(root.toString());
        try {
            assertThat(newClient(stub).generate(request).solutions()).hasSize(8);
        } finally { stub.server().stop(0); }
    }

    @Test
    void dynamicInputSpecSurvivesCandidateAndRepairSerialization() throws Exception {
        var root = (tools.jackson.databind.node.ObjectNode) objectMapper.readTree(validPackageResponse());
        var spec = (tools.jackson.databind.node.ObjectNode) root.get("inputSpec");
        spec.put("version", 2).put("maxTotalTokens", 11);
        ((tools.jackson.databind.node.ObjectNode) spec.at("/lines/0/tokens/0")).put("name", "n");
        spec.withArray("lines").addObject().put("repeat", "1").putArray("tokens")
                .addObject().put("type", "INT").put("countRef", "n");
        for (var array : List.of(root.at("/problem/samples"), root.get("testCases"))) {
            for (var row : array) {
                int n = Integer.parseInt(row.get("inputData").asText().trim());
                ((tools.jackson.databind.node.ObjectNode) row).put("inputData", n + "\n" + "1 ".repeat(n).trim() + "\n");
            }
        }
        ((tools.jackson.databind.node.ObjectNode) root.get("problem")).put("sampleInput", "1\n1\n");
        StubServer stub = startSuccessfulServer(root.toString());
        try {
            var client = newClient(stub);
            var pack = client.generate(request());
            client.repair(request(), pack, List.of("check"), "check", List.of("DRAFT"));
            assertThat(objectMapper.readTree(stub.repairBody().get()).at("/package/inputSpec/lines/1/tokens/0/countRef")
                    .asText()).isEqualTo("n");
        } finally { stub.server().stop(0); }
    }

    @Test
    void targetedRepairRejectsTheSameProgramAndKeepsOtherProgramsAndCases() throws Exception {
        var target = new ReferenceFailure.Target("CPP17", "INDEPENDENT",
                ReferenceFailure.Scope.HIDDEN, ReferenceFailure.Reason.TIME);
        StubServer stub = startSuccessfulServer(validPackageResponse());
        AiProblemGenerationAgentClient.GeneratedPackage original;
        try {
            var client = newClient(stub);
            original = client.generate(request());
            assertThatThrownBy(() -> client.repairReference(request(), original, target))
                    .isInstanceOf(ReferenceFailure.CrossCheck.class);
            var feedback = objectMapper.readTree(stub.repairBody().get()).path("feedback");
            assertThat(feedback.at("/solutionTarget/reason").asText()).isEqualTo("TIME");
            assertThat(feedback.at("/solutionTarget/role").asText()).isEqualTo("INDEPENDENT");
        } finally { stub.server().stop(0); }
        var changed = startSuccessfulServer(validPackageResponse()
                .replace("return 1;", "return 2;").replace("return 0;", "return 3;"));
        try {
            var result = newClient(changed).repairReference(request(), original, target);
            assertThat(result.solutions().getFirst()).isEqualTo(original.solutions().getFirst());
            assertThat(result.solutions().getLast().sourceCode()).contains("return 2;");
            assertThat(result.testCases()).isEqualTo(original.testCases());
        } finally { changed.server().stop(0); }
    }

    private String validPackageResponse() {
        return """
                {
                  "problem": {
                    "problemKey": "generated-sample",
                    "title": "Generated Sample",
                    "statementFormat": "MARKDOWN",
                    "statementContent": "Read one integer and print it.",
                    "description": "Identity problem.",
                    "inputDescription": "One integer n.",
                    "outputDescription": "Print the one canonical answer.",
                    "outputMode": "EXACT",
                    "constraints": "1 <= n <= 10",
                    "sampleInput": "1\\n",
                    "sampleOutput": "1\\n",
                    "samples": [
                      {"inputData": "1\\n", "outputData": "1\\n"},
                      {"inputData": "2\\n", "outputData": "2\\n"}
                    ],
                    "timeLimitMs": 1000,
                    "memoryLimitMb": 256,
                    "supportedLanguages": ["CPP17"],
                    "difficulty": "EASY",
                    "tags": []
                  },
                  "inputSpec": {
                    "lines": [{"repeat": "1", "tokens": [{"type": "INT", "min": 1, "max": 10}]}],
                    "maxTotalTokens": 1,
                    "maxBytes": 32,
                    "semanticRules": []
                  },
                  "solutionPlan": {
                    "algorithm": "Print the input.",
                    "proof": "The required output is the input.",
                    "complexity": "O(1)",
                    "pitfalls": []
                  },
                  "correctnessEvidence": [{
                    "type": "INDEPENDENT_ALGORITHM",
                    "summary": "Two implementations are executed independently.",
                    "scope": "All valid inputs.",
                    "independentFromSolutions": true,
                    "executable": true,
                    "limitations": []
                  }],
                  "validator": {
                    "language": "CPP17",
                    "sourceCode": "int main(){return 0;}",
                    "explanation": "Validates one bounded integer."
                  },
                  "solutions": [
                    {"language": "CPP17", "role": "PRIMARY", "sourceCode": "int main(){return 0;}", "explanation": "Primary"},
                    {"language": "CPP17", "role": "INDEPENDENT", "sourceCode": "int main(){return 1;}", "explanation": "Independent"}
                  ],
                  "testCases": [
                    {"category": "MINIMUM", "inputData": "3\\n", "rationale": "case 3"},
                    {"category": "MAXIMUM", "inputData": "4\\n", "rationale": "case 4"},
                    {"category": "BOUNDARY", "inputData": "5\\n", "rationale": "case 5"},
                    {"category": "NORMAL", "inputData": "6\\n", "rationale": "case 6"},
                    {"category": "ADVERSARIAL", "inputData": "7\\n", "rationale": "case 7"},
                    {"category": "RANDOM", "inputData": "8\\n", "rationale": "case 8"},
                    {"category": "STRUCTURE", "inputData": "9\\n", "rationale": "case 9"},
                    {"category": "BOUNDARY", "inputData": "10\\n", "rationale": "case 10"}
                  ],
                  "review": {
                    "approved": true,
                    "issues": [],
                    "repairGuidance": "",
                    "repairTargets": []
                  },
                  "_meta": {"candidateOnly": true}
                }
                """;
    }

    private AiProblemGenerationAgentClient newClient(StubServer stub) {
        AiGenerationProperties properties = new AiGenerationProperties();
        properties.setAgentBaseUrl("http://127.0.0.1:" + stub.server().getAddress().getPort());
        properties.setAgentToken("test-agent-token");
        properties.setTimeoutSeconds(5);
        return new AiProblemGenerationAgentClient(properties, objectMapper);
    }

    private CreateAiProblemGenerationDTO request() {
        CreateAiProblemGenerationDTO request = new CreateAiProblemGenerationDTO();
        request.setTopicHint("prefix sum range query problem");
        request.setDifficulty("EASY");
        request.setTargetLanguages(List.of("CPP17"));
        request.setTestCaseCount(8);
        request.setAdditionalRequirements("include boundary samples");
        request.setSeed(7L);
        return request;
    }

    private record StubServer(
            HttpServer server,
            AtomicReference<String> agentToken,
            AtomicReference<String> repairBody
    ) { }
}
