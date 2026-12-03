package com.example.problem.ai;

import com.example.problem.ai.AiTestCaseAgentClient;

import com.example.pojo.dto.CreateAiTestGenerationDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.common.properties.AiGenerationProperties;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiTestCaseAgentClientTests {
    private static final String FIRST_HASH = "a".repeat(64);
    private static final String SECOND_HASH = "0123456789abcdef".repeat(4);

    private final ObjectMapper objectMapper = JsonMapper.builderWithJackson2Defaults().build();
    private final AiTestCaseAgentClient client =
            new AiTestCaseAgentClient(new AiGenerationProperties(), objectMapper);

    @Test
    void discoveredAgentHandlesBothInputRoutesAndKeepsTheirValidation() throws Exception {
        StubServer stub = startServer(successResponseBytes(), false);
        try {
            stub.server().createContext("/v1/input-spec/extract", exchange -> {
                try {
                    assertThat(exchange.getRequestHeaders().getFirst("X-Agent-Token")).isEqualTo("test-token");
                    exchange.getRequestBody().readAllBytes();
                    byte[] response = """
                            {"inputSpec":{"lines":[{"repeat":"1","tokens":[{"type":"INT","min":0,"max":10}]}],
                            "maxTotalTokens":1,"maxBytes":64,"semanticRules":[]},"assumptions":[]}
                            """.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                } finally {
                    exchange.close();
                }
            });
            AiGenerationProperties properties = new AiGenerationProperties();
            properties.setAgentDiscoveryEnabled(true);
            properties.setAgentBaseUrl("http://127.0.0.1:1");
            properties.setAgentToken("test-token");
            LoadBalancerClient discovery = mock(LoadBalancerClient.class);
            when(discovery.choose("oj-agent")).thenReturn(new DefaultServiceInstance(
                    "agent-a", "oj-agent", "127.0.0.1", stub.server().getAddress().getPort(), false));
            var http = new AiTestCaseAgentClient(properties, objectMapper, discovery);

            assertThat(http.generateCall(problem(), request(), null).value()).singleElement()
                    .extracting(AiTestCaseAgentClient.GeneratedCandidate::inputData).isEqualTo("5 8\n");
            assertThat(http.extractInputSpec(problem()).value().maxBytes()).isEqualTo(64);
            properties.setMaxResponseBytes(10);
            assertThatThrownBy(() -> http.generateCall(problem(), request(), null))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("byte limit");
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void parsesStrictCandidateResponse() {
        String body = validGenerateResponse(candidate(
                "BOUNDARY",
                "1 2\n",
                "basic boundary",
                List.of("lower-bound")
        ));

        var candidates = client.parseResponse(body, 1);

        assertThat(candidates).hasSize(1);
        assertThat(candidates.getFirst().inputData()).isEqualTo("1 2\n");
        assertThat(candidates.getFirst().coveredRisks()).containsExactly("lower-bound");
    }

    @Test
    void parsesEmptyInputDataForProblemsWithoutStdin() {
        String body = validGenerateResponse(candidate(
                "MINIMUM",
                "",
                "the program has no standard input",
                List.of()
        ));

        var candidates = client.parseResponse(body, 1);

        assertThat(candidates).singleElement()
                .extracting(AiTestCaseAgentClient.GeneratedCandidate::inputData)
                .isEqualTo("");
    }

    @Test
    void preservesValidatedKnowledgeReferencesInAudit() throws Exception {
        ObjectNode response = validGenerateResponseNode(candidate("NORMAL", "5 8\n", "normal", List.of()));
        ((ObjectNode) response.get("_meta")).set("retrieval", validRetrieval());
        StubServer stub = startServer(writeJson(response).getBytes(StandardCharsets.UTF_8), false);
        try {
            var call = newHttpClient(stub, 1_048_576).generateCall(problem(), request(), null);
            JsonNode audit = objectMapper.readTree(call.rawResponse());
            assertThat(audit.path("retrieval").path("status").asText()).isEqualTo("HIT");
            assertThat(audit.path("retrieval").path("sources").get(0).path("source").asText())
                    .isEqualTo("numbers.md");
            assertThat(call.rawResponse()).doesNotContain("inputData", "retrievedKnowledge", "apiKey");
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void rejectsUnboundedOrContradictoryKnowledgeMetadata() {
        for (String invalidCase : List.of("status", "context", "duration", "duplicate", "score", "path", "title")) {
            ObjectNode retrieval = validRetrieval();
            switch (invalidCase) {
                case "status" -> retrieval.put("status", "UNAVAILABLE");
                case "context" -> retrieval.put("contextChars", 12001);
                case "duration" -> retrieval.put("durationMs", 13);
                case "duplicate" -> ((ArrayNode) retrieval.get("sources")).add(retrieval.get("sources").get(0).deepCopy());
                case "score" -> ((ObjectNode) retrieval.get("sources").get(0)).put("score", -1);
                case "path" -> ((ObjectNode) retrieval.get("sources").get(0)).put("source", "../private/answers.md");
                case "title" -> ((ObjectNode) retrieval.get("sources").get(0)).put("title", "Title\nprivate data");
                default -> throw new AssertionError(invalidCase);
            }
            ObjectNode response = validGenerateResponseNode(candidate("NORMAL", "1\n", "normal", List.of()));
            ((ObjectNode) response.get("_meta")).set("retrieval", retrieval);
            assertThatThrownBy(() -> client.parseResponse(writeJson(response), 1))
                    .as(invalidCase).isInstanceOf(IllegalStateException.class).hasMessageContaining("retrieval");
        }
    }

    @Test
    void rejectsRetrievedTextOrQueriesInAuditMetadata() {
        for (boolean nested : List.of(false, true)) {
            ObjectNode retrieval = validRetrieval();
            ObjectNode target = nested ? (ObjectNode) retrieval.get("sources").get(0) : retrieval;
            target.put(nested ? "text" : "query", "must never be persisted");
            ObjectNode response = validGenerateResponseNode(candidate("NORMAL", "1\n", "normal", List.of()));
            ((ObjectNode) response.get("_meta")).set("retrieval", retrieval);
            assertThatThrownBy(() -> client.parseResponse(writeJson(response), 1))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("unknown fields");
        }
    }

    private ObjectNode validRetrieval() {
        ObjectNode retrieval = objectMapper.createObjectNode();
        retrieval.put("version", "milvus-bm25-v1");
        retrieval.put("mode", "BM25");
        retrieval.put("status", "HIT");
        retrieval.put("durationMs", 1);
        retrieval.put("contextChars", 100);
        ObjectNode source = retrieval.putArray("sources").addObject();
        source.put("id", "kt_" + "1".repeat(24));
        source.put("title", "Integer boundaries");
        source.put("source", "numbers.md");
        source.put("revision", "a".repeat(16));
        source.put("score", 5.0);
        return retrieval;
    }

    @Test
    void rejectsExpectedOutputField() {
        ObjectNode candidate = candidate("NORMAL", "1\n", "normal", List.of());
        candidate.put("expectedOutput", "1\n");
        String body = validGenerateResponse(candidate);

        assertThatThrownBy(() -> client.parseResponse(body, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unknown fields");
    }

    @Test
    void rejectsMoreCandidatesThanRequested() {
        String body = validGenerateResponse(
                candidate("NORMAL", "1\n", "normal", List.of()),
                candidate("NORMAL", "2\n", "normal", List.of())
        );

        assertThatThrownBy(() -> client.parseResponse(body, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("more test cases");
    }

    @Test
    void rejectsGenerateResponseWithoutWorkflowMetadata() {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        ((ObjectNode) response.path("_meta")).remove("workflow");

        assertThatThrownBy(() -> client.parseResponse(writeJson(response), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("workflow");
    }

    @Test
    void rejectsWorkflowApprovedCountThatContradictsReturnedCandidates() {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        workflow(response).put("approvedCount", 0);

        assertThatThrownBy(() -> client.parseResponse(writeJson(response), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("approvedCount");
    }

    @Test
    void rejectsStaleReviewerOrRepairPromptVersions() {
        ObjectNode staleReviewer = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        ((ObjectNode) workflow(staleReviewer).path("promptVersions"))
                .put("reviewer", "reviewer-v1");

        assertThatThrownBy(() -> client.parseResponse(writeJson(staleReviewer), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("reviewer");

        ObjectNode staleRepair = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        ((ObjectNode) workflow(staleRepair).path("promptVersions"))
                .put("repair", "repair-v1");

        assertThatThrownBy(() -> client.parseResponse(writeJson(staleRepair), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("repair");
    }

    @Test
    void rejectsUnknownWorkflowRejectionReason() {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        ObjectNode workflow = workflow(response);
        workflow.put("rejectedCount", 1);
        workflow.withObject("rejectionReasons").put("MADE_UP_CODE", 1);

        assertThatThrownBy(() -> client.parseResponse(writeJson(response), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("rejection reason");
    }

    @Test
    void rejectsWorkflowThatExceedsRepairRoundOrCallBudgets() {
        ObjectNode excessiveRepairs = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        workflow(excessiveRepairs).put("repairRounds", 3);

        assertThatThrownBy(() -> client.parseResponse(writeJson(excessiveRepairs), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("repairRounds");

        ObjectNode excessiveStageCalls = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        workflow(excessiveStageCalls).put("stageCalls", 8);

        assertThatThrownBy(() -> client.parseResponse(writeJson(excessiveStageCalls), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stageCalls");

        ObjectNode excessiveModelCalls = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        workflow(excessiveModelCalls).put("modelCalls", 8);

        assertThatThrownBy(() -> client.parseResponse(writeJson(excessiveModelCalls), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("modelCalls");
    }

    @Test
    void rejectsWorkflowAttemptAuditThatDoesNotMatchModelCalls() {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        ((ArrayNode) workflow(response).path("attempts")).remove(0);

        assertThatThrownBy(() -> client.parseResponse(writeJson(response), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("attempts");
    }

    @Test
    void acceptsSchemaErrorAttemptWithoutHttpStatus() {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        ObjectNode attempt = (ObjectNode) ((ArrayNode) workflow(response).path("attempts")).get(2);
        attempt.put("outcome", "SCHEMA_ERROR");
        attempt.putNull("httpStatus");

        var candidates = client.parseResponse(writeJson(response), 1);

        assertThat(candidates).hasSize(1);
    }

    @Test
    void rejectsCompletedWorkflowMarkedAsTruncated() {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        workflow(response).put("truncated", true);

        assertThatThrownBy(() -> client.parseResponse(writeJson(response), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("truncated");
    }

    @Test
    void exposesValidatedPartialWorkflowStatus() throws Exception {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "5 8\n", "ordinary values", List.of("normal-case"))
        );
        ObjectNode workflow = workflow(response);
        workflow.put("status", "PARTIAL");
        workflow.put("truncated", true);
        workflow.put("deadlineReached", true);
        workflow.put("workflowFailure", "DEADLINE_REACHED");
        StubServer stub = startServer(writeJson(response).getBytes(StandardCharsets.UTF_8), false);
        try {
            AiTestCaseAgentClient httpClient = newHttpClient(stub, 1_048_576);

            var call = httpClient.generateCall(problem(), request(), null);

            assertThat(call.workflowStatus()).isEqualTo("PARTIAL");
            assertThat(call.value()).hasSize(1);
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void acceptsCompletedRepairWhenInitialBatchHadNothingToReview() {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "2\n", "repaired candidate", List.of("normal-case"))
        );
        ObjectNode workflow = workflow(response);
        workflow.put("repairRounds", 1);
        workflow.put("stageCalls", 4);
        workflow.put("modelCalls", 4);
        ObjectNode stageCounts = (ObjectNode) workflow.path("stageCallCounts");
        stageCounts.put("reviewer", 1);
        stageCounts.put("repair", 1);
        workflowAttempt((ArrayNode) workflow.path("attempts"), "repair");
        workflow.put("generatedCount", 2);
        workflow.put("localAcceptedCount", 1);
        workflow.put("reviewedCount", 1);
        workflow.put("rejectedCount", 1);
        workflow.putObject("rejectionReasons").put("DUPLICATE_INPUT", 1);

        var candidates = client.parseResponse(writeJson(response), 1);

        assertThat(candidates).singleElement()
                .extracting(AiTestCaseAgentClient.GeneratedCandidate::inputData)
                .isEqualTo("2\n");
    }

    @Test
    void rejectsInvalidExistingInputHash() {
        assertThatThrownBy(() -> new AiTestCaseAgentClient.ExistingSummary(
                1,
                List.of("sha256:first"),
                Map.of("NORMAL", 1)
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("inputHashes");
    }

    @Test
    void sendsExistingSummaryPayloadAndAuthenticationToken() throws Exception {
        StubServer stub = startServer(successResponseBytes(), false);
        try {
            AiTestCaseAgentClient httpClient = newHttpClient(stub, 1_048_576);
            var summary = new AiTestCaseAgentClient.ExistingSummary(
                    3,
                    List.of(FIRST_HASH, SECOND_HASH),
                    Map.of("NORMAL", 2, "BOUNDARY", 1)
            );

            var call = httpClient.generateCall(problem(), request(), null, summary);

            assertThat(call.value()).singleElement()
                    .extracting(AiTestCaseAgentClient.GeneratedCandidate::inputData)
                    .isEqualTo("5 8\n");
            assertThat(stub.agentToken().get()).isEqualTo("test-token");
            JsonNode payload = objectMapper.readTree(stub.requestBody().get());
            assertThat(payload.path("problem").path("problemKey").asText()).isEqualTo("a-plus-b");
            assertThat(payload.path("generation").path("caseCount").asInt()).isEqualTo(1);
            JsonNode summaryNode = payload.path("existingSummary");
            assertThat(summaryNode.path("existingCount").asInt()).isEqualTo(3);
            assertThat(summaryNode.path("inputHashes").toString())
                    .isEqualTo("[\"%s\",\"%s\"]".formatted(FIRST_HASH, SECOND_HASH));
            assertThat(summaryNode.path("categoryCounts").path("NORMAL").asInt()).isEqualTo(2);
            assertThat(summaryNode.path("categoryCounts").path("BOUNDARY").asInt()).isEqualTo(1);
            assertThat(payload.has("model")).isFalse();
            assertThat(stub.requestBody().get()).doesNotContain("apiKey");
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void auditPromptNeverFallsBackToRequestBodyContainingInputHashes() throws Exception {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "5 8\n", "ordinary values", List.of("normal-case"))
        );
        StubServer stub = startServer(writeJson(response).getBytes(StandardCharsets.UTF_8), false);
        try {
            AiTestCaseAgentClient httpClient = newHttpClient(stub, 1_048_576);
            var summary = new AiTestCaseAgentClient.ExistingSummary(
                    1,
                    List.of(FIRST_HASH),
                    Map.of("NORMAL", 1)
            );

            var call = httpClient.generateCall(problem(), request(), null, summary);

            assertThat(stub.requestBody().get()).contains(FIRST_HASH);
            assertThat(call.prompt())
                    .isNotBlank()
                    .doesNotContain(FIRST_HASH)
                    .doesNotContain("existingSummary")
                    .doesNotContain("problemKey");
            assertThat(call.rawResponse())
                    .doesNotContain(FIRST_HASH)
                    .doesNotContain("inputData")
                    .contains("candidateCount")
                    .contains("workflow");
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void rejectsGenerateResponseWithoutPromptVersion() {
        ObjectNode response = validGenerateResponseNode(
                candidate("NORMAL", "1\n", "normal", List.of())
        );
        ((ObjectNode) response.path("_meta")).remove("prompt");

        assertThatThrownBy(() -> client.parseResponse(writeJson(response), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("prompt");
    }

    @Test
    void oldGenerateCallOverloadDelegatesWithEmptyExistingSummary() throws Exception {
        StubServer stub = startServer(successResponseBytes(), false);
        try {
            AiTestCaseAgentClient httpClient = newHttpClient(stub, 1_048_576);

            var call = httpClient.generateCall(problem(), request(), null);

            assertThat(call.value()).hasSize(1);
            JsonNode summaryNode = objectMapper.readTree(stub.requestBody().get()).path("existingSummary");
            assertThat(summaryNode.path("existingCount").asInt()).isZero();
            assertThat(summaryNode.path("inputHashes").isArray()).isTrue();
            assertThat(summaryNode.path("inputHashes").isEmpty()).isTrue();
            assertThat(summaryNode.path("categoryCounts").isObject()).isTrue();
            assertThat(summaryNode.path("categoryCounts").isEmpty()).isTrue();
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void rejectsOversizedChunkedResponseBeforeParsing() throws Exception {
        byte[] oversizedResponse = (new String(successResponseBytes(), StandardCharsets.UTF_8)
                + " ".repeat(256)).getBytes(StandardCharsets.UTF_8);
        StubServer stub = startServer(oversizedResponse, true);
        try {
            AiTestCaseAgentClient httpClient = newHttpClient(stub, 64);

            assertThatThrownBy(() -> httpClient.generateCall(problem(), request(), null))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("response exceeds the configured byte limit of 64 bytes");
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void rejectsAgentResponseThatIsNotValidUtf8() throws Exception {
        byte[] invalidUtf8 = new byte[]{'{', '"', 'x', '"', ':', '"', (byte) 0xc3, 0x28, '"', '}'};
        StubServer stub = startServer(invalidUtf8, false);
        try {
            AiTestCaseAgentClient httpClient = newHttpClient(stub, 1_048_576);

            assertThatThrownBy(() -> httpClient.generateCall(problem(), request(), null))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("valid UTF-8");
        } finally {
            stub.server().stop(0);
        }
    }

    @Test
    void rejectsInputSpecWithTooManyNestedRules() throws Exception {
        ObjectNode response = objectMapper.createObjectNode();
        ObjectNode spec = response.putObject("inputSpec");
        var lines = spec.putArray("lines");
        for (int index = 0; index <= com.example.common.aigen.InputSpec.MAX_LINES; index++) {
            ObjectNode line = lines.addObject();
            line.put("repeat", "1");
            line.putArray("tokens");
        }
        spec.putNull("maxTotalTokens");
        spec.putNull("maxBytes");
        spec.putArray("semanticRules");
        response.putArray("assumptions");
        StubServer stub = startExtractServer(writeJson(response).getBytes(StandardCharsets.UTF_8));
        try {
            AiTestCaseAgentClient httpClient = newHttpClient(stub, 1_048_576);

            assertThatThrownBy(() -> httpClient.extractInputSpec(problem()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("inputSpec.lines");
        } finally {
            stub.server().stop(0);
        }
    }

    private byte[] successResponseBytes() {
        return validGenerateResponse(candidate(
                "NORMAL",
                "5 8\n",
                "ordinary values",
                List.of("normal-case")
        )).getBytes(StandardCharsets.UTF_8);
    }

    private String validGenerateResponse(ObjectNode... candidates) {
        return writeJson(validGenerateResponseNode(candidates));
    }

    private ObjectNode validGenerateResponseNode(ObjectNode... candidates) {
        ObjectNode root = objectMapper.createObjectNode();
        var testCases = root.putArray("testCases");
        for (ObjectNode candidate : candidates) {
            testCases.add(candidate);
        }
        root.set("_meta", validMeta(candidates.length));
        return root;
    }

    private ObjectNode validMeta(int candidateCount) {
        ObjectNode meta = objectMapper.createObjectNode();
        meta.put("prompt", "workflow-v1: planner/generator/local-validator/reviewer/repair");
        meta.put("promptTokens", 6);
        meta.put("completionTokens", 9);
        meta.put("durationMs", 12);

        ObjectNode workflow = meta.putObject("workflow");
        workflow.put("version", "multi-role-v1");
        workflow.put("status", "COMPLETED");
        workflow.put("maxRepairRounds", 2);
        workflow.put("repairRounds", 0);
        workflow.put("maxStageCalls", 7);
        workflow.put("stageCalls", 3);
        workflow.put("maxModelCalls", 7);
        workflow.put("modelCalls", 3);
        ObjectNode stageCallCounts = workflow.putObject("stageCallCounts");
        stageCallCounts.put("planner", 1);
        stageCallCounts.put("generator", 1);
        stageCallCounts.put("reviewer", 1);
        stageCallCounts.put("repair", 0);
        ObjectNode promptVersions = workflow.putObject("promptVersions");
        promptVersions.put("planner", "planner-v1");
        promptVersions.put("generator", "generator-v1");
        promptVersions.put("reviewer", "reviewer-v3");
        promptVersions.put("repair", "repair-v2");
        var attempts = workflow.putArray("attempts");
        workflowAttempt(attempts, "planner");
        workflowAttempt(attempts, "generator");
        workflowAttempt(attempts, "reviewer");
        workflow.put("generatedCount", candidateCount);
        workflow.put("localAcceptedCount", candidateCount);
        workflow.put("reviewedCount", candidateCount);
        workflow.put("approvedCount", candidateCount);
        workflow.put("rejectedCount", 0);
        workflow.putObject("rejectionReasons");
        workflow.put("truncated", false);
        workflow.put("deadlineReached", false);
        workflow.put("callLimitReached", false);
        workflow.putNull("workflowFailure");
        return meta;
    }

    private void workflowAttempt(ArrayNode attempts, String stage) {
        ObjectNode attempt = attempts.addObject();
        attempt.put("stage", stage);
        attempt.put("kind", "PRIMARY");
        attempt.put("outcome", "HTTP_2XX");
        attempt.put("httpStatus", 200);
    }

    private ObjectNode candidate(
            String category,
            String inputData,
            String explanation,
            List<String> coveredRisks
    ) {
        ObjectNode candidate = objectMapper.createObjectNode();
        candidate.put("category", category);
        candidate.put("inputData", inputData);
        candidate.put("explanation", explanation);
        var risks = candidate.putArray("coveredRisks");
        coveredRisks.forEach(risks::add);
        return candidate;
    }

    private ObjectNode workflow(ObjectNode response) {
        return (ObjectNode) response.path("_meta").path("workflow");
    }

    private String writeJson(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            throw new AssertionError("Failed to serialize test fixture", ex);
        }
    }

    private StubServer startServer(byte[] response, boolean chunked) throws IOException {
        AtomicReference<String> agentToken = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/test-cases/generate", exchange -> {
            try {
                agentToken.set(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
                requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, chunked ? 0 : response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return new StubServer(server, agentToken, requestBody);
    }

    private StubServer startExtractServer(byte[] response) throws IOException {
        AtomicReference<String> agentToken = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/input-spec/extract", exchange -> {
            try {
                agentToken.set(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
                requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return new StubServer(server, agentToken, requestBody);
    }

    private AiTestCaseAgentClient newHttpClient(StubServer stub, int maxResponseBytes) {
        AiGenerationProperties properties = new AiGenerationProperties();
        properties.setAgentBaseUrl("http://localhost:" + stub.server().getAddress().getPort());
        properties.setAgentToken("test-token");
        properties.setMaxResponseBytes(maxResponseBytes);
        return new AiTestCaseAgentClient(properties, objectMapper);
    }

    private CreateAiTestGenerationDTO request() {
        CreateAiTestGenerationDTO request = new CreateAiTestGenerationDTO();
        request.setCaseCount(1);
        request.setStrategy("BALANCED");
        request.setCategories(List.of("NORMAL"));
        return request;
    }

    private ProblemEntity problem() {
        ProblemEntity problem = new ProblemEntity();
        problem.setProblemKey("a-plus-b");
        problem.setTitle("A + B");
        problem.setDescription("Add two integers.");
        problem.setInputDescription("Two integers.");
        problem.setOutputDescription("Their sum.");
        problem.setConstraintsText("0 <= a, b <= 10");
        problem.setSampleInput("1 2\n");
        problem.setSampleOutput("3\n");
        problem.setTimeLimitMs(1000L);
        problem.setMemoryLimitMb(256L);
        return problem;
    }

    private record StubServer(
            HttpServer server,
            AtomicReference<String> agentToken,
            AtomicReference<String> requestBody
    ) {
    }
}
