package com.example.problem.ai;

import com.example.common.aigen.InputSpec;
import com.example.common.aigen.InputSpecValidator;
import com.example.common.exception.BusinessException;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.CreateAiProblemGenerationDTO;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class AiProblemGenerationAgentClient {
    private static final Logger log = LoggerFactory.getLogger(AiProblemGenerationAgentClient.class);
    private static final Pattern PROBLEM_KEY = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");
    private static final Pattern NON_CANONICAL_OUTPUT = Pattern.compile(
            "\\b(?:any\\s+(?:one|valid|pair|answer|solution|order|arrangement|permutation)"
                    + "|arbitrary\\s+(?:valid\\s+)?(?:answer|solution|pair|output)"
                    + "|(?:in\\s+)?any\\s+order)\\b"
                    + "|\\b(?:multiple|several)\\s+(?:valid\\s+)?"
                    + "(?:answers?|solutions?|pairs?|outputs?).{0,80}"
                    + "(?:accepted|valid)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );
    private static final Set<String> LANGUAGES = Set.of("JAVA21", "CPP17");
    private static final Set<String> CATEGORIES = Set.of("MINIMUM", "MAXIMUM", "BOUNDARY", "NORMAL", "ADVERSARIAL", "RANDOM", "STRUCTURE");
    private static final Set<String> EVIDENCE_TYPES = Set.of("EXECUTABLE_ORACLE", "INDEPENDENT_ALGORITHM", "MATHEMATICAL_INVARIANT", "HUMAN_REVIEW");
    private static final Set<String> ROOT_FIELDS = Set.of("problem", "inputSpec", "solutionPlan", "correctnessEvidence", "validator", "solutions", "testCases", "review", "_meta");
    private final AiGenerationProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final AiAgentEndpoint agentEndpoint;

    public AiProblemGenerationAgentClient(AiGenerationProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, null);
    }

    @Autowired
    public AiProblemGenerationAgentClient(AiGenerationProperties properties, ObjectMapper objectMapper, LoadBalancerClient loadBalancer) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.agentEndpoint = new AiAgentEndpoint(properties, loadBalancer);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(properties.getTimeoutSeconds(), 15)))
                .build();
    }

    /** Checks whether the Python agent can complete one minimal real LLM request. */
    public boolean isHealthy() {
        if (properties.getAgentToken() == null || properties.getAgentToken().isBlank()) return false;
        URI base;
        try {
            base = agentEndpoint.origin();
        } catch (RuntimeException ex) {
            return false;
        }
        return isHealthy(base);
    }

    private boolean isHealthy(URI base) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder()
                    .uri(base.resolve("/v1/ai/health"))
                    .timeout(Duration.ofSeconds(Math.max(1, properties.getHealthTimeoutSeconds())))
                    .header("X-Agent-Token", properties.getAgentToken())
                    .GET()
                    .build();
        } catch (IllegalArgumentException ex) {
            return false;
        }
        try {
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                byte[] body = input.readNBytes(4097);
                if (response.statusCode() < 200 || response.statusCode() >= 300 || body.length > 4096) {
                    return false;
                }
                JsonNode root = objectMapper.readTree(body);
                return root != null && root.isObject()
                        && "ok".equalsIgnoreCase(root.path("status").asText())
                        && root.path("ready").asBoolean(false);
            }
        } catch (IOException ex) {
            return false;
        } catch (RuntimeException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Performs the fail-fast readiness gate used before accepting a new whole-problem task.
     * The response intentionally contains no token or provider details.
     */
    public void requireReady() {
        if (!properties.isAgentDiscoveryEnabled()
                && (properties.getAgentBaseUrl() == null || properties.getAgentBaseUrl().isBlank())) {
            throw new BusinessException(503, "AI agent is not configured");
        }
        if (properties.getAgentToken() == null || properties.getAgentToken().isBlank()) {
            throw new BusinessException(503, "AI agent token is not configured");
        }
        URI base;
        try {
            base = agentEndpoint.origin();
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(503, "AI agent endpoint is invalid");
        }
        if (!isHealthy(base)) {
            throw new BusinessException(503,
                    "AI agent is not ready; check the endpoint, token, and LLM provider");
        }
    }

    public GeneratedPackage generate(CreateAiProblemGenerationDTO request) {
        ObjectNode body = objectMapper.createObjectNode();
        body.set("request", requestNode(request));
        return parse(send("v1/problems/generate", serialize(body)), request);
    }

    public GeneratedPackage repair(
            CreateAiProblemGenerationDTO request,
            GeneratedPackage current,
            List<String> issues,
            String repairGuidance,
            List<String> repairTargets
    ) {
        if (current == null) throw new IllegalArgumentException("current package is required");
        ObjectNode body = objectMapper.createObjectNode();
        body.set("request", requestNode(request));
        ObjectNode candidate = body.putObject("package");
        candidate.set("problem", current.problem());
        candidate.set("inputSpec", objectMapper.valueToTree(current.inputSpec()));
        candidate.set("solutionPlan", current.solutionPlan());
        candidate.set("correctnessEvidence", objectMapper.valueToTree(current.correctnessEvidence()));
        candidate.set("validator", objectMapper.valueToTree(current.validator()));
        candidate.set("solutions", objectMapper.valueToTree(current.solutions()));
        candidate.set("testCases", objectMapper.valueToTree(current.testCases()));
        ObjectNode feedback = body.putObject("feedback");
        var issueArray = feedback.putArray("issues");
        issues.forEach(issueArray::add);
        feedback.put("repairGuidance", repairGuidance);
        var targetArray = feedback.putArray("repairTargets");
        repairTargets.forEach(targetArray::add);
        return parse(send("v1/problems/repair", serialize(body)), request);
    }

    private ObjectNode requestNode(CreateAiProblemGenerationDTO request) {
        ObjectNode data = objectMapper.createObjectNode();
        data.put("topicHint", request.getTopicHint());
        data.put("difficulty", request.getDifficulty());
        data.put("testCaseCount", request.getTestCaseCount());
        data.put("additionalRequirements",
                request.getAdditionalRequirements() == null ? "" : request.getAdditionalRequirements());
        if (request.getSeed() == null) data.putNull("seed"); else data.put("seed", request.getSeed());
        var languages = data.putArray("targetLanguages");
        request.getTargetLanguages().forEach(languages::add);
        return data;
    }

    private String serialize(JsonNode body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Unable to serialize AI problem request", ex);
        }
    }

    private String send(String route, String payload) {
        if (properties.getAgentToken() == null || properties.getAgentToken().isBlank()) {
            throw new BusinessException(503, "AI agent token is not configured");
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(agentEndpoint.uri(route))
                .timeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                .header("Content-Type", "application/json")
                .header("X-Agent-Token", properties.getAgentToken())
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                if (response.statusCode() == 429) {
                    throw new AiAgentCallException(429, "AI agent capacity is unavailable", AiAgentCallException.Outcome.NOT_ACCEPTED);
                }
                if (response.statusCode() >= 500) {
                    String detail = "";
                    try {
                        byte[] error = input.readNBytes(Math.max(1, properties.getMaxResponseBytes()) + 1);
                        if (error.length <= properties.getMaxResponseBytes()) detail = new String(error, StandardCharsets.UTF_8);
                    } catch (IOException | RuntimeException ignored) {
                        // An unreadable error body does not make a possibly accepted request safe to replay.
                    }
                    throw new AiAgentCallException(502, agentFailureMessage(response.statusCode(), detail), AiAgentCallException.Outcome.UNKNOWN);
                }
                byte[] body = input.readNBytes(Math.max(1, properties.getMaxResponseBytes()) + 1);
                if (body.length > properties.getMaxResponseBytes()) throw new BusinessException(502, "AI problem package is too large");
                String text = new String(body, StandardCharsets.UTF_8);
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new BusinessException(502, agentFailureMessage(response.statusCode(), text));
                }
                return text;
            }
        } catch (HttpTimeoutException ex) {
            throw new AiAgentCallException(504, "AI problem generation timed out", AiAgentCallException.Outcome.UNKNOWN);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AiAgentCallException(503, "AI problem generation was interrupted", AiAgentCallException.Outcome.UNKNOWN);
        } catch (IOException ex) {
            throw new AiAgentCallException(503, "AI agent is unavailable", AiAgentCallException.Outcome.UNKNOWN);
        }
    }

    private String agentFailureMessage(int status, String body) {
        String prefix = "AI problem generation failed: HTTP " + status;
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode error = root == null ? null : root.get("error");
            if (error == null || !error.isTextual()) return prefix;
            String detail = sanitizeAgentError(error.asText());
            return detail == null ? prefix : prefix + " - " + detail;
        } catch (Exception ignored) {
            return prefix;
        }
    }

    private String sanitizeAgentError(String value) {
        if (value == null || value.isBlank()) return null;
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.contains("authorization") || lower.contains("bearer ")
                || lower.contains("api_key") || lower.contains("api-key")
                || lower.contains("password") || lower.contains("secret")
                || lower.contains("token=")) {
            return null;
        }
        StringBuilder cleaned = new StringBuilder(Math.min(value.length(), 320));
        boolean previousWhitespace = false;
        for (int i = 0; i < value.length() && cleaned.length() < 300; i++) {
            char character = value.charAt(i);
            boolean whitespace = Character.isWhitespace(character) || Character.isISOControl(character);
            if (whitespace) {
                if (!previousWhitespace && !cleaned.isEmpty()) cleaned.append(' ');
            } else {
                cleaned.append(character);
            }
            previousWhitespace = whitespace;
        }
        String result = cleaned.toString().trim();
        return result.isBlank() ? null : result;
    }

    private GeneratedPackage parse(String body, CreateAiProblemGenerationDTO request) {
        try {
            JsonNode root = objectMapper.readTree(body);
            rejectUnknown(root, ROOT_FIELDS, "package");
            JsonNode problem = requiredObject(root, "problem");
            List<GeneratedSample> samples = validateProblem(problem, request);
            InputSpec inputSpec = objectMapper.treeToValue(requiredObject(root, "inputSpec"), InputSpec.class);
            for (GeneratedSample sample : samples) {
                List<InputSpecValidator.Violation> violations = InputSpecValidator.validate(sample.inputData(), inputSpec);
                if (!violations.isEmpty()) {
                    throw new BusinessException(422, "Generated sample input violates InputSpec: " + violations.getFirst().message());
                }
            }
            JsonNode plan = requiredObject(root, "solutionPlan");
            rejectUnknown(plan, Set.of("algorithm", "proof", "complexity", "pitfalls"), "solutionPlan");
            List<GeneratedEvidence> evidence = parseEvidence(requiredArray(root, "correctnessEvidence"));
            GeneratedValidator validator = parseValidator(requiredObject(root, "validator"));
            List<GeneratedSolution> solutions = parseSolutions(requiredArray(root, "solutions"), request);
            Set<String> sampleInputs = new HashSet<>();
            samples.forEach(item -> sampleInputs.add(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(item.inputData())));
            List<GeneratedTestCase> testCases = parseTests(requiredArray(root, "testCases"), inputSpec, request.getTestCaseCount(), sampleInputs);
            JsonNode review = requiredObject(root, "review");
            rejectUnknown(review, Set.of("approved", "issues", "repairGuidance", "repairTargets"), "review");
            if (!review.path("approved").asBoolean(false)) throw new BusinessException(422, "AI problem package review was not approved");
            return new GeneratedPackage(problem, samples, inputSpec, plan, evidence, validator, solutions, testCases, review, root.get("_meta"));
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("AI problem package failed deterministic response parsing", ex);
            throw new BusinessException(422, "AI problem package is invalid");
        }
    }

    private List<GeneratedSample> validateProblem(JsonNode node, CreateAiProblemGenerationDTO request) {
        rejectUnknown(node, Set.of("problemKey", "title", "statementFormat", "statementContent", "description", "inputDescription", "outputDescription", "outputMode", "constraints", "sampleInput", "sampleOutput", "samples", "timeLimitMs", "memoryLimitMb", "supportedLanguages", "difficulty", "tags"), "problem");
        String key = requiredText(node, "problemKey", 64);
        if (!PROBLEM_KEY.matcher(key).matches()) throw new BusinessException(422, "Generated problemKey is invalid");
        requiredText(node, "title", 255);
        String format = requiredText(node, "statementFormat", 16);
        if (!Set.of("PLAIN", "MARKDOWN", "LATEX").contains(format)) throw new BusinessException(422, "Generated statement format is invalid");
        requiredText(node, "statementContent", 100000);
        requiredText(node, "description", 100000);
        requiredText(node, "inputDescription", 100000);
        String outputDescription = requiredText(node, "outputDescription", 100000);
        String outputMode = requiredText(node, "outputMode", 16);
        if (!outputMode.equals("EXACT")) {
            throw new BusinessException(422, "Generated outputMode must be EXACT");
        }
        if (NON_CANONICAL_OUTPUT.matcher(outputDescription).find()
                || outputDescription.contains("\u4efb\u610f")
                || outputDescription.contains("\u4efb\u9009")) {
            throw new BusinessException(422,
                    "Generated outputDescription must define one canonical output");
        }
        requiredText(node, "constraints", 100000);
        String legacyInput = text(node, "sampleInput", 65536, false);
        String legacyOutput = requiredText(node, "sampleOutput", 65536);
        long time = node.path("timeLimitMs").asLong(-1), memory = node.path("memoryLimitMb").asLong(-1);
        if (time < 100 || time > 60000 || memory < 16 || memory > 2048) throw new BusinessException(422, "Generated resource limits are invalid");
        if (!request.getDifficulty().equals(node.path("difficulty").asText())) throw new BusinessException(422, "Generated difficulty does not match request");
        if (!node.path("supportedLanguages").isArray() || node.path("supportedLanguages").isEmpty()) throw new BusinessException(422, "Generated languages are missing");
        Set<String> generatedLanguages = new HashSet<>();
        for (JsonNode language : node.path("supportedLanguages")) {
            if (!LANGUAGES.contains(language.asText()) || !generatedLanguages.add(language.asText())) throw new BusinessException(422, "Generated language is invalid");
        }
        if (!generatedLanguages.equals(new HashSet<>(request.getTargetLanguages()))) throw new BusinessException(422, "Generated languages do not match request");
        JsonNode rawSamples = requiredArray(node, "samples");
        if (rawSamples.size() < 2 || rawSamples.size() > 5) throw new BusinessException(422, "Generated samples must contain 2-5 entries");
        List<GeneratedSample> samples = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode sample : rawSamples) {
            rejectUnknown(sample, Set.of("inputData", "outputData"), "sample");
            String input = text(sample, "inputData", 65536, false);
            String output = requiredText(sample, "outputData", 65536);
            if (!seen.add(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(input))) throw new BusinessException(422, "Generated samples contain duplicate inputs");
            samples.add(new GeneratedSample(input, output));
        }
        if (!legacyInput.equals(samples.getFirst().inputData()) || !legacyOutput.equals(samples.getFirst().outputData())) {
            throw new BusinessException(422, "Legacy sampleInput/sampleOutput must match the first sample");
        }
        return samples;
    }

    private List<GeneratedEvidence> parseEvidence(JsonNode array) {
        if (array.size() < 1 || array.size() > 4) throw new BusinessException(422, "Correctness evidence must contain 1-4 entries");
        boolean independent = false, executable = false;
        List<GeneratedEvidence> result = new ArrayList<>();
        for (JsonNode node : array) {
            rejectUnknown(node, Set.of("type", "summary", "scope", "independentFromSolutions", "executable", "limitations"), "correctnessEvidence");
            String type = requiredText(node, "type", 32);
            if (!EVIDENCE_TYPES.contains(type)) throw new BusinessException(422, "Correctness evidence type is invalid");
            if (!node.path("independentFromSolutions").isBoolean() || !node.path("executable").isBoolean()) throw new BusinessException(422, "Correctness evidence flags are invalid");
            JsonNode limitations = requiredArray(node, "limitations");
            if (limitations.size() > 16) throw new BusinessException(422, "Correctness evidence limitations are too many");
            List<String> limitationTexts = new ArrayList<>();
            for (JsonNode item : limitations) limitationTexts.add(requiredTextValue(item, 500, "correctnessEvidence limitation"));
            result.add(new GeneratedEvidence(type, requiredText(node, "summary", 8000), requiredText(node, "scope", 4000), node.path("independentFromSolutions").asBoolean(), node.path("executable").asBoolean(), limitationTexts));
            independent |= node.path("independentFromSolutions").asBoolean();
            executable |= node.path("executable").asBoolean();
        }
        if (!independent || !executable) throw new BusinessException(422, "Correctness evidence must include an independent executable check");
        return result;
    }

    private GeneratedValidator parseValidator(JsonNode node) {
        rejectUnknown(node, Set.of("language", "sourceCode", "explanation"), "validator");
        String language = requiredText(node, "language", 16);
        if (!language.equals("CPP17")) throw new BusinessException(422, "Generated validator must use CPP17");
        return new GeneratedValidator(language, requiredText(node, "sourceCode", 65536), requiredText(node, "explanation", 5000));
    }

    private List<GeneratedSolution> parseSolutions(JsonNode array, CreateAiProblemGenerationDTO request) {
        int expected = request.getTargetLanguages().size() * 2;
        if (array.size() != expected) throw new BusinessException(422, "Generated package must contain exactly one primary and one independent solution per language");
        Set<String> keys = new HashSet<>();
        Map<String, Set<String>> sourcesByLanguage = new HashMap<>();
        List<GeneratedSolution> result = new ArrayList<>();
        for (JsonNode node : array) {
            rejectUnknown(node, Set.of("language", "role", "sourceCode", "explanation"), "solution");
            String language = requiredText(node, "language", 16);
            String role = requiredText(node, "role", 32);
            if (!LANGUAGES.contains(language) || !request.getTargetLanguages().contains(language)) throw new BusinessException(422, "Generated solution language is invalid");
            if (!Set.of("PRIMARY", "INDEPENDENT").contains(role)) throw new BusinessException(422, "Generated solution role is invalid");
            String source = requiredText(node, "sourceCode", 65536);
            String key = language + ":" + role;
            if (!keys.add(key)) throw new BusinessException(422, "Generated solutions contain duplicates");
            if (!sourcesByLanguage.computeIfAbsent(language, ignored -> new HashSet<>()).add(source.trim())) throw new BusinessException(422, "Primary and independent solutions must differ");
            result.add(new GeneratedSolution(language, role, source, requiredText(node, "explanation", 5000)));
        }
        for (String language : request.getTargetLanguages()) {
            if (!keys.contains(language + ":PRIMARY") || !keys.contains(language + ":INDEPENDENT")) throw new BusinessException(422, "Generated solution matrix is incomplete");
        }
        return result;
    }

    private List<GeneratedTestCase> parseTests(JsonNode array, InputSpec spec, int requestedCount, Set<String> sampleInputs) {
        if (array.size() != requestedCount) throw new BusinessException(422, "Generated package test case count must exactly match request");
        Set<String> canonical = new HashSet<>(sampleInputs);
        Set<String> categories = new HashSet<>();
        List<GeneratedTestCase> result = new ArrayList<>();
        for (JsonNode node : array) {
            rejectUnknown(node, Set.of("category", "inputData", "rationale"), "testCase");
            String category = requiredText(node, "category", 32);
            String input = text(node, "inputData", 65536, false);
            if (!CATEGORIES.contains(category)) throw new BusinessException(422, "Generated test category is invalid");
            if (!canonical.add(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(input))) throw new BusinessException(422, "Generated test inputs contain duplicates or duplicate a sample");
            if (TestCaseInputNormalizer.utf8Length(input) > 65536) throw new BusinessException(422, "Generated test input is too large");
            List<InputSpecValidator.Violation> violations = InputSpecValidator.validate(input, spec);
            if (!violations.isEmpty()) throw new BusinessException(422, "Generated test input violates InputSpec: " + violations.getFirst().message());
            result.add(new GeneratedTestCase(category, input, requiredText(node, "rationale", 1000)));
            categories.add(category);
        }
        if (categories.size() < 3) throw new BusinessException(422, "Generated tests do not cover enough categories");
        return result;
    }

    private void rejectUnknown(JsonNode node, Set<String> allowed, String location) {
        if (node == null || !node.isObject()) throw new BusinessException(422, location + " must be an object");
        var fields = node.propertyNames().iterator();
        while (fields.hasNext()) if (!allowed.contains(fields.next())) throw new BusinessException(422, location + " contains an unknown field");
    }
    private JsonNode requiredObject(JsonNode root, String field) { JsonNode node = root.get(field); if (node == null || !node.isObject()) throw new BusinessException(422, field + " must be an object"); return node; }
    private JsonNode requiredArray(JsonNode root, String field) { JsonNode node = root.get(field); if (node == null || !node.isArray()) throw new BusinessException(422, field + " must be an array"); return node; }
    private String requiredText(JsonNode node, String field, int max) { return text(node, field, max, true); }
    private String text(JsonNode node, String field, int max, boolean nonBlank) { JsonNode value = node.get(field); if (value == null || !value.isTextual() || value.asText().length() > max || (nonBlank && value.asText().isBlank())) throw new BusinessException(422, field + " is invalid"); return value.asText(); }
    private String requiredTextValue(JsonNode value, int max, String name) { if (value == null || !value.isTextual() || value.asText().isBlank() || value.asText().length() > max) throw new BusinessException(422, name + " is invalid"); return value.asText(); }

    public record GeneratedPackage(JsonNode problem, List<GeneratedSample> samples, InputSpec inputSpec, JsonNode solutionPlan, List<GeneratedEvidence> correctnessEvidence, GeneratedValidator validator, List<GeneratedSolution> solutions, List<GeneratedTestCase> testCases, JsonNode review, JsonNode meta) { }
    public record GeneratedSample(String inputData, String outputData) { }
    public record GeneratedEvidence(String type, String summary, String scope, boolean independentFromSolutions, boolean executable, List<String> limitations) { }
    public record GeneratedValidator(String language, String sourceCode, String explanation) { }
    public record GeneratedSolution(String language, String role, String sourceCode, String explanation) { }
    public record GeneratedTestCase(String category, String inputData, String rationale) { }
}
