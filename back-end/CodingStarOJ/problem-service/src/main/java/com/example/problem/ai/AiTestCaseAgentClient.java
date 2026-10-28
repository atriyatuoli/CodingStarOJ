package com.example.problem.ai;

import com.example.common.aigen.InputSpec;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.CreateAiTestGenerationDTO;
import com.example.pojo.entity.ProblemEntity;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class AiTestCaseAgentClient {
    private static final Set<String> ALLOWED_CATEGORIES = Set.of(
            "NORMAL", "BOUNDARY", "MINIMUM", "MAXIMUM", "ADVERSARIAL", "NO_SOLUTION", "RANDOM"
    );
    private static final Set<String> GENERATE_ROOT_FIELDS = Set.of("testCases", "_meta");
    private static final Set<String> GENERATE_META_FIELDS = Set.of(
            "prompt", "promptTokens", "completionTokens", "durationMs", "workflow", "retrieval"
    );
    private static final Set<String> WORKFLOW_FIELDS = Set.of(
            "version", "status", "maxRepairRounds", "repairRounds",
            "maxStageCalls", "stageCalls", "maxModelCalls", "modelCalls",
            "stageCallCounts", "promptVersions", "attempts", "generatedCount",
            "localAcceptedCount", "reviewedCount", "approvedCount",
            "rejectedCount", "rejectionReasons", "truncated", "deadlineReached",
            "callLimitReached", "workflowFailure"
    );
    private static final Set<String> WORKFLOW_STAGES = Set.of(
            "planner", "generator", "reviewer", "repair"
    );
    private static final Set<String> WORKFLOW_ATTEMPT_FIELDS = Set.of(
            "stage", "kind", "outcome", "httpStatus"
    );
    private static final Set<String> WORKFLOW_ATTEMPT_KINDS = Set.of(
            "PRIMARY", "RETRY", "STRUCTURED_FALLBACK"
    );
    private static final Set<String> WORKFLOW_ATTEMPT_OUTCOMES = Set.of(
            "HTTP_2XX", "HTTP_429", "HTTP_5XX", "HTTP_ERROR",
            "TIMEOUT", "NETWORK_ERROR", "RESPONSE_TOO_LARGE",
            "REQUEST_ERROR", "REQUEST_ENCODING_ERROR", "SCHEMA_ERROR"
    );
    private static final Map<String, String> PROMPT_VERSIONS = Map.of(
            "planner", "planner-v1",
            "generator", "generator-v1",
            "reviewer", "reviewer-v3",
            "repair", "repair-v2"
    );
    private static final Set<String> WORKFLOW_FAILURES = Set.of(
            "DEADLINE_REACHED", "MODEL_CALL_LIMIT_REACHED",
            "LLM_STAGE_FAILED", "REPAIR_ROUNDS_EXHAUSTED"
    );
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final Set<String> WORKFLOW_REJECTION_REASONS = Set.of(
            "ADDITIONAL_REQUIREMENT", "CATEGORY_MISMATCH", "CATEGORY_QUOTA",
            "COVERAGE_MISMATCH", "DUPLICATE_INPUT", "EMPTY_INPUT", "INVALID_UTF8",
            "LINE_COUNT", "MAX_BYTES", "MAX_TOTAL_TOKENS", "NO_STDIN",
            "REDUNDANT_COVERAGE", "SEMANTIC_RULE", "STRUCTURE_INVALID",
            "TOKEN_COUNT", "TOKEN_VALUE"
    );
    private static final String WORKFLOW_VERSION = "multi-role-v1";
    private static final String WORKFLOW_PROMPT =
            "workflow-v1: planner/generator/local-validator/reviewer/repair";
    private static final int MAX_REPAIR_ROUNDS = 2;
    private static final int MAX_WORKFLOW_CALLS = 7;
    private static final long DURATION_TOLERANCE_MS = 5_000;
    private static final Set<String> CANDIDATE_FIELDS = Set.of(
            "category", "inputData", "explanation", "coveredRisks"
    );
    private static final Set<String> SPEC_ROOT_FIELDS = Set.of("inputSpec", "assumptions", "_meta");
    private static final Set<String> SPEC_FIELDS = Set.of(
            "lines", "maxTotalTokens", "maxBytes", "semanticRules"
    );
    private static final Set<String> LINE_FIELDS = Set.of("repeat", "tokens");
    private static final Set<String> TOKEN_FIELDS = Set.of("type", "min", "max");
    private static final int MAX_COVERED_RISKS = 32;
    private static final int MAX_ASSUMPTIONS = 64;
    private static final ExistingSummary EMPTY_EXISTING_SUMMARY =
            new ExistingSummary(0, List.of(), Map.of());

    private final AiGenerationProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final AiAgentEndpoint agentEndpoint;

    public AiTestCaseAgentClient(AiGenerationProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, null);
    }

    @Autowired
    public AiTestCaseAgentClient(AiGenerationProperties properties, ObjectMapper objectMapper, LoadBalancerClient loadBalancer) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.agentEndpoint = new AiAgentEndpoint(properties, loadBalancer);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(properties.getTimeoutSeconds(), 15)))
                .build();
    }

    public List<GeneratedCandidate> generate(ProblemEntity problem, CreateAiTestGenerationDTO request) {
        return generateCall(problem, request, null).value();
    }

    public AgentCall<List<GeneratedCandidate>> generateCall(
            ProblemEntity problem,
            CreateAiTestGenerationDTO request,
            InputSpec inputSpec
    ) {
        return generateCall(problem, request, inputSpec, EMPTY_EXISTING_SUMMARY);
    }

    public AgentCall<List<GeneratedCandidate>> generateCall(
            ProblemEntity problem,
            CreateAiTestGenerationDTO request,
            InputSpec inputSpec,
            ExistingSummary existingSummary
    ) {
        ObjectNode payload = buildGeneratePayload(
                problem,
                request,
                inputSpec,
                existingSummary == null ? EMPTY_EXISTING_SUMMARY : existingSummary
        );
        AgentResponse response = send(payload, "generate");
        ParsedGenerateResponse parsed = parseGenerateResponse(
                response.body(),
                request.getCaseCount(),
                requestedCategories(request),
                response.durationMs()
        );
        return new AgentCall<>(
                parsed.candidates(),
                parsed.auditPrompt(),
                parsed.auditResponse(),
                parsed.promptTokens(),
                parsed.completionTokens(),
                response.durationMs(),
                parsed.workflowStatus()
        );
    }

    public AgentCall<InputSpec> extractInputSpec(ProblemEntity problem) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.set("problem", buildProblemPayload(problem));
        AgentResponse response = send(payload, "extract");
        return new AgentCall<>(
                parseInputSpecResponse(response.body()),
                response.auditPrompt(),
                response.body(),
                response.promptTokens(),
                response.completionTokens(),
                response.durationMs(),
                null
        );
    }

    List<GeneratedCandidate> parseResponse(String responseBody, int requestedCount) {
        return parseGenerateResponse(
                responseBody,
                requestedCount,
                ALLOWED_CATEGORIES,
                0
        ).candidates();
    }

    private ParsedGenerateResponse parseGenerateResponse(
            String responseBody,
            int requestedCount,
            Set<String> requestedCategories,
            long transportDurationMs
    ) {
        try {
            JsonNode generated = objectMapper.readTree(responseBody);
            rejectUnknownFields(generated, GENERATE_ROOT_FIELDS, "root");
            JsonNode testCases = generated.get("testCases");
            if (testCases == null || !testCases.isArray() || testCases.isEmpty()) {
                throw new IllegalStateException("Python agent response testCases must be a non-empty array");
            }
            if (testCases.size() > requestedCount) {
                throw new IllegalStateException("Python agent returned more test cases than requested");
            }
            List<GeneratedCandidate> candidates = new ArrayList<>();
            for (JsonNode item : testCases) {
                rejectUnknownFields(item, CANDIDATE_FIELDS, "candidate");
                String category = requiredText(item, "category");
                if (!ALLOWED_CATEGORIES.contains(category)) {
                    throw new IllegalStateException("Python agent returned unsupported category: " + category);
                }
                if (!requestedCategories.contains(category)) {
                    throw new IllegalStateException("Python agent returned a category that was not requested: " + category);
                }
                String inputData = requiredString(item, "inputData");
                String explanation = requiredText(item, "explanation");
                if (explanation.length() > 2000) {
                    throw new IllegalStateException("explanation is too long");
                }
                JsonNode risksNode = item.get("coveredRisks");
                if (risksNode == null || !risksNode.isArray()) {
                    throw new IllegalStateException("coveredRisks must be an array");
                }
                if (risksNode.size() > MAX_COVERED_RISKS) {
                    throw new IllegalStateException("coveredRisks contains too many items");
                }
                List<String> risks = new ArrayList<>();
                for (JsonNode risk : risksNode) {
                    if (!risk.isTextual()) {
                        throw new IllegalStateException("coveredRisks must contain strings");
                    }
                    if (risk.asText().length() > 100) {
                        throw new IllegalStateException("coveredRisks contains an item that is too long");
                    }
                    risks.add(risk.asText());
                }
                candidates.add(new GeneratedCandidate(category, inputData, explanation, risks));
            }
            ParsedWorkflowMetadata metadata = parseWorkflowMetadata(
                    generated.get("_meta"),
                    candidates.size(),
                    requestedCount,
                    transportDurationMs
            );
            return new ParsedGenerateResponse(
                    List.copyOf(candidates),
                    metadata.promptTokens(),
                    metadata.completionTokens(),
                    metadata.auditPrompt(),
                    workflowAuditResponse(generated.get("_meta").get("workflow"),
                            generated.get("_meta").get("retrieval"), candidates.size()),
                    metadata.workflowStatus()
            );
        } catch (JacksonException ex) {
            throw new IllegalStateException("Python agent returned invalid JSON", ex);
        }
    }

    private ParsedWorkflowMetadata parseWorkflowMetadata(
            JsonNode meta,
            int candidateCount,
            int requestedCount,
            long transportDurationMs
    ) {
        rejectUnknownFields(meta, GENERATE_META_FIELDS, "_meta");
        if (!WORKFLOW_PROMPT.equals(requiredText(meta, "prompt"))) {
            throw new IllegalStateException("Python agent _meta.prompt version is unsupported");
        }
        Integer promptTokens = nullableNonNegativeInt(meta, "promptTokens");
        Integer completionTokens = nullableNonNegativeInt(meta, "completionTokens");
        long durationMs = requiredNonNegativeLong(meta, "durationMs");
        validateRetrievalMetadata(meta.get("retrieval"), durationMs);
        long configuredTimeoutMs = Math.max(1, properties.getTimeoutSeconds()) * 1000L;
        if (durationMs > configuredTimeoutMs
                || (transportDurationMs > 0 && durationMs > transportDurationMs + DURATION_TOLERANCE_MS)) {
            throw new IllegalStateException("Python agent _meta.durationMs is implausible");
        }

        JsonNode workflow = meta.get("workflow");
        rejectUnknownFields(workflow, WORKFLOW_FIELDS, "_meta.workflow");
        if (!WORKFLOW_VERSION.equals(requiredText(workflow, "version"))) {
            throw new IllegalStateException("Python agent workflow version is unsupported");
        }
        String status = requiredText(workflow, "status");
        if (!Set.of("COMPLETED", "PARTIAL").contains(status)) {
            throw new IllegalStateException("Python agent workflow status is invalid");
        }

        int maxRepairRounds = requiredNonNegativeInt(workflow, "maxRepairRounds");
        int repairRounds = requiredNonNegativeInt(workflow, "repairRounds");
        if (maxRepairRounds > MAX_REPAIR_ROUNDS || repairRounds > maxRepairRounds) {
            throw new IllegalStateException(
                    "Python agent workflow maxRepairRounds/repairRounds budget is invalid"
            );
        }
        int expectedCallBudget = 3 + 2 * maxRepairRounds;
        int maxStageCalls = requiredNonNegativeInt(workflow, "maxStageCalls");
        int stageCalls = requiredNonNegativeInt(workflow, "stageCalls");
        int maxModelCalls = requiredNonNegativeInt(workflow, "maxModelCalls");
        int modelCalls = requiredNonNegativeInt(workflow, "modelCalls");
        if (maxStageCalls != expectedCallBudget || maxModelCalls != expectedCallBudget
                || maxStageCalls > MAX_WORKFLOW_CALLS || maxModelCalls > MAX_WORKFLOW_CALLS
                || stageCalls > maxStageCalls || modelCalls > maxModelCalls
                || stageCalls > modelCalls + 1) {
            throw new IllegalStateException(
                "Python agent workflow maxStageCalls/stageCalls/maxModelCalls/modelCalls budget is inconsistent"
            );
        }
        validateWorkflowAttempts(workflow.get("attempts"), modelCalls);

        JsonNode stageCountsNode = workflow.get("stageCallCounts");
        rejectUnknownFields(stageCountsNode, WORKFLOW_STAGES, "_meta.workflow.stageCallCounts");
        Map<String, Integer> stageCounts = new LinkedHashMap<>();
        for (String stage : List.of("planner", "generator", "reviewer", "repair")) {
            stageCounts.put(stage, requiredNonNegativeInt(stageCountsNode, stage));
        }
        long stageCountSum = stageCounts.values().stream().mapToLong(Integer::longValue).sum();
        if (stageCountSum != stageCalls
                || stageCounts.get("planner") != 1
                || stageCounts.get("generator") != 1
                || stageCounts.get("reviewer") < 1
                || stageCounts.get("reviewer") > stageCounts.get("repair") + 1
                || stageCounts.get("repair") > repairRounds
                || repairRounds > stageCounts.get("repair") + 1) {
            throw new IllegalStateException("Python agent workflow stage counts are inconsistent");
        }

        JsonNode promptVersionsNode = workflow.get("promptVersions");
        rejectUnknownFields(promptVersionsNode, WORKFLOW_STAGES, "_meta.workflow.promptVersions");
        for (Map.Entry<String, String> expected : PROMPT_VERSIONS.entrySet()) {
            if (!expected.getValue().equals(requiredText(promptVersionsNode, expected.getKey()))) {
                throw new IllegalStateException(
                        "Python agent workflow prompt version is unsupported for " + expected.getKey()
                );
            }
        }

        int generatedCount = requiredNonNegativeInt(workflow, "generatedCount");
        int localAcceptedCount = requiredNonNegativeInt(workflow, "localAcceptedCount");
        int reviewedCount = requiredNonNegativeInt(workflow, "reviewedCount");
        int approvedCount = requiredNonNegativeInt(workflow, "approvedCount");
        int rejectedCount = requiredNonNegativeInt(workflow, "rejectedCount");
        if (generatedCount < localAcceptedCount
                || localAcceptedCount < reviewedCount
                || reviewedCount < approvedCount
                || approvedCount != candidateCount
                || approvedCount > requestedCount) {
            throw new IllegalStateException(
                    "Python agent workflow generated/localAccepted/reviewed/approvedCount values are inconsistent"
            );
        }

        JsonNode rejectionReasons = workflow.get("rejectionReasons");
        if (rejectionReasons == null || !rejectionReasons.isObject()) {
            throw new IllegalStateException("Python agent _meta.workflow.rejectionReasons must be an object");
        }
        long rejectionReasonSum = 0;
        var reasonFields = rejectionReasons.properties().iterator();
        while (reasonFields.hasNext()) {
            Map.Entry<String, JsonNode> reason = reasonFields.next();
            if (!WORKFLOW_REJECTION_REASONS.contains(reason.getKey())) {
                throw new IllegalStateException("Python agent workflow rejection reason is invalid");
            }
            int count = requiredPositiveInt(reason.getValue(), "rejectionReasons." + reason.getKey());
            rejectionReasonSum += count;
        }
        if (rejectionReasonSum != rejectedCount) {
            throw new IllegalStateException("Python agent workflow rejection counts are inconsistent");
        }

        boolean truncated = requiredBoolean(workflow, "truncated");
        boolean deadlineReached = requiredBoolean(workflow, "deadlineReached");
        boolean callLimitReached = requiredBoolean(workflow, "callLimitReached");
        String workflowFailure = nullableText(workflow, "workflowFailure");
        if (workflowFailure != null && !WORKFLOW_FAILURES.contains(workflowFailure)) {
            throw new IllegalStateException("Python agent workflow failure code is invalid");
        }
        validateWorkflowOutcome(
                status,
                candidateCount,
                requestedCount,
                truncated,
                deadlineReached,
                callLimitReached,
                workflowFailure,
                repairRounds,
                maxRepairRounds,
                stageCalls,
                maxStageCalls,
                modelCalls,
                maxModelCalls,
                stageCounts
        );
        return new ParsedWorkflowMetadata(
                promptTokens,
                completionTokens,
                workflowAuditPrompt(workflow, meta.get("retrieval")),
                status
        );
    }

    private void validateWorkflowAttempts(JsonNode attemptsNode, int modelCalls) {
        if (attemptsNode == null || !attemptsNode.isArray()) {
            throw new IllegalStateException("Python agent _meta.workflow.attempts must be an array");
        }
        if (attemptsNode.size() != modelCalls || attemptsNode.size() > MAX_WORKFLOW_CALLS) {
            throw new IllegalStateException(
                    "Python agent workflow attempts must match modelCalls and the workflow budget"
            );
        }
        for (JsonNode attempt : attemptsNode) {
            rejectUnknownFields(attempt, WORKFLOW_ATTEMPT_FIELDS, "_meta.workflow.attempt");
            String stage = requiredText(attempt, "stage");
            if (!WORKFLOW_STAGES.contains(stage)) {
                throw new IllegalStateException("Python agent workflow attempt stage is invalid");
            }
            String kind = requiredText(attempt, "kind");
            if (!WORKFLOW_ATTEMPT_KINDS.contains(kind)) {
                throw new IllegalStateException("Python agent workflow attempt kind is invalid");
            }
            String outcome = requiredText(attempt, "outcome");
            if (!WORKFLOW_ATTEMPT_OUTCOMES.contains(outcome)) {
                throw new IllegalStateException("Python agent workflow attempt outcome is invalid");
            }
            Integer httpStatus = nullableNonNegativeInt(attempt, "httpStatus");
            boolean httpOutcome = outcome.startsWith("HTTP_");
            if (httpOutcome != (httpStatus != null)) {
                throw new IllegalStateException("Python agent workflow attempt HTTP status is inconsistent");
            }
            if (httpStatus != null && (httpStatus < 100 || httpStatus > 599)) {
                throw new IllegalStateException("Python agent workflow attempt HTTP status is invalid");
            }
            if ("HTTP_2XX".equals(outcome) && (httpStatus < 200 || httpStatus >= 300)) {
                throw new IllegalStateException("Python agent workflow attempt HTTP_2XX status is invalid");
            }
            if ("HTTP_429".equals(outcome) && httpStatus != 429) {
                throw new IllegalStateException("Python agent workflow attempt HTTP_429 status is invalid");
            }
            if ("HTTP_5XX".equals(outcome) && (httpStatus < 500 || httpStatus > 599)) {
                throw new IllegalStateException("Python agent workflow attempt HTTP_5XX status is invalid");
            }
            if ("HTTP_ERROR".equals(outcome)
                    && ((httpStatus >= 200 && httpStatus < 300) || httpStatus == 429
                    || (httpStatus >= 500 && httpStatus <= 599))) {
                throw new IllegalStateException("Python agent workflow attempt HTTP_ERROR status is invalid");
            }
        }
    }

    private void validateWorkflowOutcome(
            String status,
            int candidateCount,
            int requestedCount,
            boolean truncated,
            boolean deadlineReached,
            boolean callLimitReached,
            String workflowFailure,
            int repairRounds,
            int maxRepairRounds,
            int stageCalls,
            int maxStageCalls,
            int modelCalls,
            int maxModelCalls,
            Map<String, Integer> stageCounts
    ) {
        if ("COMPLETED".equals(status)) {
            if (candidateCount != requestedCount || truncated || deadlineReached
                    || callLimitReached || workflowFailure != null
                    || modelCalls < stageCalls
                    || stageCounts.get("repair") != repairRounds) {
                throw new IllegalStateException(
                        "Python agent COMPLETED workflow count/truncated/failure metadata is inconsistent"
                );
            }
            return;
        }
        if (!truncated || workflowFailure == null) {
            throw new IllegalStateException("Python agent PARTIAL workflow metadata is inconsistent");
        }
        if ("DEADLINE_REACHED".equals(workflowFailure) && !deadlineReached) {
            throw new IllegalStateException("Python agent deadline metadata is inconsistent");
        }
        if ("MODEL_CALL_LIMIT_REACHED".equals(workflowFailure)
                && (!callLimitReached || (stageCalls < maxStageCalls && modelCalls < maxModelCalls))) {
            throw new IllegalStateException("Python agent call-limit metadata is inconsistent");
        }
        if (callLimitReached && !"MODEL_CALL_LIMIT_REACHED".equals(workflowFailure)) {
            throw new IllegalStateException("Python agent call-limit failure code is inconsistent");
        }
        if ("REPAIR_ROUNDS_EXHAUSTED".equals(workflowFailure)
                && (deadlineReached || callLimitReached || repairRounds != maxRepairRounds)) {
            throw new IllegalStateException("Python agent repair exhaustion metadata is inconsistent");
        }
    }

    private void validateRetrievalMetadata(JsonNode retrieval, long workflowDurationMs) {
        if (retrieval == null) {
            return; // Responses from older Agents have no retrieval metadata.
        }
        rejectUnknownFields(retrieval, Set.of(
                "version", "mode", "status", "durationMs", "contextChars", "sources"), "_meta.retrieval");
        if (!"milvus-bm25-v1".equals(requiredText(retrieval, "version"))
                || !"BM25".equals(requiredText(retrieval, "mode"))) {
            throw new IllegalStateException("Python agent retrieval version/mode is unsupported");
        }
        String status = requiredText(retrieval, "status");
        if (!Set.of("DISABLED", "HIT", "EMPTY", "UNAVAILABLE").contains(status)) {
            throw new IllegalStateException("Python agent retrieval status is invalid");
        }
        int contextChars = requiredNonNegativeInt(retrieval, "contextChars");
        long durationMs = requiredNonNegativeLong(retrieval, "durationMs");
        JsonNode sources = retrieval.get("sources");
        if (durationMs > workflowDurationMs || contextChars > 12000
                || sources == null || !sources.isArray() || sources.size() > 8) {
            throw new IllegalStateException("Python agent retrieval budget is invalid");
        }
        if ("HIT".equals(status) ? sources.isEmpty() || contextChars == 0 : !sources.isEmpty() || contextChars != 0) {
            throw new IllegalStateException("Python agent retrieval status and sources are inconsistent");
        }
        Set<String> ids = new HashSet<>();
        for (JsonNode source : sources) {
            rejectUnknownFields(source, Set.of("id", "title", "source", "revision", "score"), "retrieval source");
            String id = requiredText(source, "id");
            String title = requiredText(source, "title");
            String path = requiredText(source, "source");
            String revision = requiredText(source, "revision");
            JsonNode score = source.get("score");
            if (!id.matches("kt_[0-9a-f]{24}") || !ids.add(id) || title.length() > 160
                    || path.length() > 256 || !revision.matches("[0-9a-f]{16}")
                    || score == null || !score.isNumber() || !Double.isFinite(score.doubleValue())
                    || score.doubleValue() <= 0) {
                throw new IllegalStateException("Python agent retrieval source is invalid");
            }
        }
    }

    private String workflowAuditPrompt(JsonNode workflow, JsonNode retrieval) {
        ObjectNode audit = objectMapper.createObjectNode();
        audit.put("stage", "generate");
        audit.set("workflow", workflow.deepCopy());
        if (retrieval != null) {
            audit.set("retrieval", retrieval.deepCopy());
        }
        return writeAuditMetadata(audit);
    }

    private String workflowAuditResponse(JsonNode workflow, JsonNode retrieval, int candidateCount) {
        ObjectNode audit = objectMapper.createObjectNode();
        audit.put("candidateCount", candidateCount);
        audit.set("workflow", workflow.deepCopy());
        if (retrieval != null) {
            audit.set("retrieval", retrieval.deepCopy());
        }
        return writeAuditMetadata(audit);
    }

    private String writeAuditMetadata(ObjectNode audit) {
        try {
            return objectMapper.writeValueAsString(audit);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed to serialize Python workflow audit metadata", ex);
        }
    }

    private InputSpec parseInputSpecResponse(String responseBody) {
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            rejectUnknownFields(root, SPEC_ROOT_FIELDS, "root");
            validateTextArray(root.get("assumptions"), MAX_ASSUMPTIONS, 500, "assumptions");
            JsonNode specNode = root.get("inputSpec");
            validateSpecNode(specNode);
            return objectMapper.treeToValue(specNode, InputSpec.class);
        } catch (JacksonException | IllegalArgumentException ex) {
            throw new IllegalStateException("Python agent returned an invalid inputSpec", ex);
        }
    }

    private void validateSpecNode(JsonNode specNode) {
        rejectUnknownFields(specNode, SPEC_FIELDS, "inputSpec");
        JsonNode lines = specNode.get("lines");
        if (lines == null || !lines.isArray()) {
            throw new IllegalStateException("inputSpec.lines must be an array");
        }
        if (lines.size() > InputSpec.MAX_LINES) {
            throw new IllegalStateException("inputSpec.lines contains too many items");
        }
        int totalTokenRules = 0;
        for (JsonNode line : lines) {
            rejectUnknownFields(line, LINE_FIELDS, "inputSpec line");
            String repeat = requiredText(line, "repeat");
            if (!Set.of("1", "n", "*").contains(repeat)) {
                throw new IllegalStateException("inputSpec line repeat is invalid");
            }
            JsonNode tokens = line.get("tokens");
            if (tokens == null || !tokens.isArray()) {
                throw new IllegalStateException("inputSpec line tokens must be an array");
            }
            if (tokens.size() > InputSpec.MAX_TOKENS_PER_LINE) {
                throw new IllegalStateException("inputSpec line tokens contains too many items");
            }
            totalTokenRules += tokens.size();
            if (totalTokenRules > InputSpec.MAX_TOTAL_TOKEN_RULES) {
                throw new IllegalStateException("inputSpec contains too many token rules");
            }
            for (JsonNode token : tokens) {
                rejectUnknownFields(token, TOKEN_FIELDS, "inputSpec token");
                String type = requiredText(token, "type");
                if (!Set.of("INT", "LONG", "FLOAT", "STRING").contains(type)) {
                    throw new IllegalStateException("inputSpec token type is invalid");
                }
                Long minimum = nullableLong(token, "min");
                Long maximum = nullableLong(token, "max");
                if (minimum != null && maximum != null && minimum > maximum) {
                    throw new IllegalStateException("inputSpec token minimum exceeds maximum");
                }
            }
        }
        nullableNonNegativeIntOrNull(specNode, "maxTotalTokens");
        nullableNonNegativeIntOrNull(specNode, "maxBytes");
        JsonNode semanticRules = specNode.get("semanticRules");
        if (semanticRules != null && !semanticRules.isArray()) {
            throw new IllegalStateException("inputSpec.semanticRules must be an array");
        }
        if (semanticRules != null) {
            validateTextArray(
                    semanticRules,
                    InputSpec.MAX_SEMANTIC_RULES,
                    InputSpec.MAX_SEMANTIC_RULE_LENGTH,
                    "inputSpec.semanticRules"
            );
        }
    }

    private void validateTextArray(JsonNode node, int maxItems, int maxLength, String field) {
        if (node == null || node.isNull()) {
            return;
        }
        if (!node.isArray() || node.size() > maxItems) {
            throw new IllegalStateException(field + " must be an array with at most " + maxItems + " items");
        }
        for (JsonNode item : node) {
            if (!item.isTextual() || item.asText().isBlank() || item.asText().length() > maxLength) {
                throw new IllegalStateException(field + " contains an invalid string");
            }
        }
    }

    private Long nullableLong(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalStateException(field + " must be null or a 64-bit integer");
        }
        return value.asLong();
    }

    private Integer nullableNonNegativeIntOrNull(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 0) {
            throw new IllegalStateException(field + " must be null or a non-negative 32-bit integer");
        }
        return value.asInt();
    }

    private AgentResponse send(ObjectNode payload, String stage) {
        long started = System.nanoTime();
        String prompt;
        try {
            prompt = objectMapper.writeValueAsString(payload);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed to serialize Python agent request", ex);
        }
        HttpResponse<InputStream> response = sendHttp(prompt, endpoint(stage));
        if (response.statusCode() == 429 || response.statusCode() >= 500) {
            // Status is transport evidence even when the error body is oversized or malformed.
            try { response.body().close(); } catch (IOException ignored) { }
            throw new AiAgentCallException(response.statusCode(), "Python agent request failed with HTTP " + response.statusCode(),
                    response.statusCode() == 429 ? AiAgentCallException.Outcome.NOT_ACCEPTED : AiAgentCallException.Outcome.UNKNOWN);
        }
        String responseBody = readResponseBody(response);
        long durationMs = Math.max(0, (System.nanoTime() - started) / 1_000_000);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("Python agent request failed with HTTP " + response.statusCode()
                    + errorSuffix(responseBody));
        }
        JsonNode root = readJson(responseBody);
        JsonNode meta = root == null ? null : root.get("_meta");
        return new AgentResponse(
                responseBody,
                metaInt(meta, "promptTokens"),
                metaInt(meta, "completionTokens"),
                durationMs,
                safeAuditPrompt(stage)
        );
    }

    private HttpResponse<InputStream> sendHttp(String requestBody, String endpoint) {
        if (properties.getAgentToken() == null || properties.getAgentToken().isBlank()) {
            throw new IllegalStateException("AI agent token is not configured");
        }
        try {
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(properties.getTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8));
            if (properties.getAgentToken() != null && !properties.getAgentToken().isBlank()) {
                requestBuilder.header("X-Agent-Token", properties.getAgentToken());
            }
            return httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException ex) {
            throw new AiAgentCallException(504, "Python agent request timed out", AiAgentCallException.Outcome.UNKNOWN);
        } catch (IOException ex) {
            throw new AiAgentCallException(503, "Python agent network request failed", AiAgentCallException.Outcome.UNKNOWN);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AiAgentCallException(503, "Python agent request interrupted", AiAgentCallException.Outcome.UNKNOWN);
        }
    }

    private String readResponseBody(HttpResponse<InputStream> response) {
        int maxResponseBytes = properties.getMaxResponseBytes();
        if (maxResponseBytes <= 0 || maxResponseBytes == Integer.MAX_VALUE) {
            throw new IllegalStateException(
                    "Python agent response byte limit must be between 1 and " + (Integer.MAX_VALUE - 1)
            );
        }
        long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1);
        try (InputStream input = response.body()) {
            if (contentLength > maxResponseBytes) {
                throw new IllegalStateException(
                        "Python agent response exceeds the configured byte limit of "
                                + maxResponseBytes + " bytes (Content-Length: " + contentLength + ")"
                );
            }
            byte[] bytes = input.readNBytes(maxResponseBytes + 1);
            if (bytes.length > maxResponseBytes) {
                throw new IllegalStateException(
                        "Python agent response exceeds the configured byte limit of "
                                + maxResponseBytes + " bytes"
                );
            }
            return decodeUtf8(bytes);
        } catch (IOException ex) {
            throw new AiAgentCallException(503, "Python agent response body was interrupted", AiAgentCallException.Outcome.UNKNOWN);
        }
    }

    private String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalStateException("Python agent response must be valid UTF-8", ex);
        }
    }

    private ObjectNode buildGeneratePayload(
            ProblemEntity problem,
            CreateAiTestGenerationDTO request,
            InputSpec inputSpec,
            ExistingSummary existingSummary
    ) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.set("problem", buildProblemPayload(problem));
        ObjectNode generationNode = payload.putObject("generation");
        generationNode.put("caseCount", request.getCaseCount());
        generationNode.put("strategy", request.getStrategy());
        ArrayNode categoriesNode = generationNode.putArray("categories");
        request.getCategories().forEach(categoriesNode::add);
        putNullable(generationNode, "seed", request.getSeed());
        putNullable(generationNode, "additionalRequirements", request.getAdditionalRequirements());
        if (inputSpec == null) {
            generationNode.putNull("inputSpec");
        } else {
            generationNode.set("inputSpec", objectMapper.valueToTree(inputSpec));
        }
        ObjectNode summaryNode = payload.putObject("existingSummary");
        summaryNode.put("existingCount", existingSummary.existingCount());
        ArrayNode hashesNode = summaryNode.putArray("inputHashes");
        existingSummary.inputHashes().forEach(hashesNode::add);
        ObjectNode categoryCountsNode = summaryNode.putObject("categoryCounts");
        existingSummary.categoryCounts().forEach(categoryCountsNode::put);
        return payload;
    }

    private ObjectNode buildProblemPayload(ProblemEntity problem) {
        ObjectNode problemNode = objectMapper.createObjectNode();
        putNullable(problemNode, "problemKey", problem.getProblemKey());
        putNullable(problemNode, "title", problem.getTitle());
        putNullable(problemNode, "description", problem.getDescription());
        putNullable(problemNode, "inputDescription", problem.getInputDescription());
        putNullable(problemNode, "outputDescription", problem.getOutputDescription());
        putNullable(problemNode, "constraintsText", problem.getConstraintsText());
        putNullable(problemNode, "sampleInput", problem.getSampleInput());
        putNullable(problemNode, "sampleOutput", problem.getSampleOutput());
        putNullable(problemNode, "timeLimitMs", problem.getTimeLimitMs());
        putNullable(problemNode, "memoryLimitMb", problem.getMemoryLimitMb());
        return problemNode;
    }

    private JsonNode readJson(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (JacksonException ex) {
            return null;
        }
    }

    private void rejectUnknownFields(JsonNode node, Set<String> allowedFields, String location) {
        if (node == null || !node.isObject()) {
            throw new IllegalStateException("Python agent " + location + " must be an object");
        }
        Set<String> fields = new HashSet<>();
        node.propertyNames().iterator().forEachRemaining(fields::add);
        fields.removeAll(allowedFields);
        if (!fields.isEmpty()) {
            throw new IllegalStateException("Python agent " + location + " contains unknown fields: " + fields);
        }
    }

    private String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalStateException(field + " must be a non-empty string");
        }
        return value.asText();
    }

    private String requiredString(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) {
            throw new IllegalStateException(field + " must be a string");
        }
        return value.asText();
    }

    private Set<String> requestedCategories(CreateAiTestGenerationDTO request) {
        if (request == null || request.getCategories() == null || request.getCategories().isEmpty()) {
            throw new IllegalArgumentException("generation categories must not be empty");
        }
        Set<String> categories = Set.copyOf(request.getCategories());
        if (!ALLOWED_CATEGORIES.containsAll(categories)) {
            throw new IllegalArgumentException("generation categories contains an invalid value");
        }
        return categories;
    }

    private int requiredNonNegativeInt(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 0) {
            throw new IllegalStateException(field + " must be a non-negative integer");
        }
        return value.asInt();
    }

    private int requiredPositiveInt(JsonNode value, String field) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() <= 0) {
            throw new IllegalStateException(field + " must be a positive integer");
        }
        return value.asInt();
    }

    private Integer nullableNonNegativeInt(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null) {
            throw new IllegalStateException(field + " is required");
        }
        if (value.isNull()) {
            return null;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 0) {
            throw new IllegalStateException(field + " must be null or a non-negative integer");
        }
        return value.asInt();
    }

    private long requiredNonNegativeLong(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new IllegalStateException(field + " must be a non-negative integer");
        }
        return value.asLong();
    }

    private boolean requiredBoolean(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isBoolean()) {
            throw new IllegalStateException(field + " must be a boolean");
        }
        return value.asBoolean();
    }

    private String nullableText(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null) {
            throw new IllegalStateException(field + " is required");
        }
        if (value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalStateException(field + " must be null or a non-empty string");
        }
        return value.asText();
    }

    private String safeAuditPrompt(String stage) {
        return switch (stage) {
            case "extract" -> "input-spec-v2: structured problem data";
            case "generate" -> WORKFLOW_PROMPT;
            default -> "agent-stage:" + stage;
        };
    }

    private String endpoint(String stage) {
        String path = switch (stage) {
            case "extract" -> "v1/input-spec/extract";
            default -> "v1/test-cases/generate";
        };
        return agentEndpoint.uri(path).toString();
    }

    private void putNullable(ObjectNode node, String field, String value) {
        if (value == null) node.putNull(field);
        else node.put(field, value);
    }

    private void putNullable(ObjectNode node, String field, Long value) {
        if (value == null) node.putNull(field);
        else node.put(field, value);
    }

    private Integer metaInt(JsonNode meta, String field) {
        JsonNode value = meta == null ? null : meta.get(field);
        return value != null && value.canConvertToInt() ? value.asInt() : null;
    }

    private String errorSuffix(String responseBody) {
        JsonNode error = readJson(responseBody);
        JsonNode message = error == null ? null : error.get("error");
        if (message != null && message.isTextual() && !message.asText().isBlank()) {
            String text = message.asText();
            return ": " + (text.length() > 500 ? text.substring(0, 500) : text);
        }
        return "";
    }

    public record GeneratedCandidate(
            String category,
            String inputData,
            String explanation,
            List<String> coveredRisks
    ) {
    }

    public record ExistingSummary(
            int existingCount,
            List<String> inputHashes,
            Map<String, Integer> categoryCounts
    ) {
        public ExistingSummary {
            if (existingCount < 0) {
                throw new IllegalArgumentException("existingCount must not be negative");
            }
            inputHashes = inputHashes == null ? List.of() : List.copyOf(inputHashes);
            categoryCounts = categoryCounts == null ? Map.of() : Map.copyOf(categoryCounts);
            if (inputHashes.stream().anyMatch(
                    hash -> hash == null || !SHA256_PATTERN.matcher(hash).matches()
            )) {
                throw new IllegalArgumentException(
                        "inputHashes must contain only 64-character lowercase SHA-256 hex strings"
                );
            }
            if (new HashSet<>(inputHashes).size() != inputHashes.size()) {
                throw new IllegalArgumentException("inputHashes must not contain duplicates");
            }
            if (inputHashes.size() > existingCount) {
                throw new IllegalArgumentException("existingCount must cover every input hash");
            }
            if (!ALLOWED_CATEGORIES.containsAll(categoryCounts.keySet())) {
                throw new IllegalArgumentException("categoryCounts contains an invalid category");
            }
            if (categoryCounts.values().stream().anyMatch(count -> count < 0)) {
                throw new IllegalArgumentException("categoryCounts must not contain negative values");
            }
            long categorized = categoryCounts.values().stream().mapToLong(Integer::longValue).sum();
            if (categorized > existingCount) {
                throw new IllegalArgumentException("categoryCounts must not exceed existingCount");
            }
        }
    }

    public record AgentCall<T>(
            T value,
            String prompt,
            String rawResponse,
            Integer promptTokens,
            Integer completionTokens,
            long durationMs,
            String workflowStatus
    ) {
        public AgentCall(
                T value,
                String prompt,
                String rawResponse,
                Integer promptTokens,
                Integer completionTokens,
                long durationMs
        ) {
            this(value, prompt, rawResponse, promptTokens, completionTokens, durationMs, null);
        }
    }

    private record AgentResponse(
            String body,
            Integer promptTokens,
            Integer completionTokens,
            long durationMs,
            String auditPrompt
    ) {
    }

    private record ParsedGenerateResponse(
            List<GeneratedCandidate> candidates,
            Integer promptTokens,
            Integer completionTokens,
            String auditPrompt,
            String auditResponse,
            String workflowStatus
    ) {
    }

    private record ParsedWorkflowMetadata(
            Integer promptTokens,
            Integer completionTokens,
            String auditPrompt,
            String workflowStatus
    ) {
    }
}
