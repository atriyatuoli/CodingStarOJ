package com.example.problem.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.Set;

/** Internal artifacts only. Keep out of public events, candidate metadata and logs. */
public final class ProblemCheckpoint {
    public static final int MAX_BYTES = 768 * 1024;
    private static final Set<String> STAGES = Set.of("problem_draft", "statement_samples", "solution_plan",
            "correctness_evidence", "validator", "primary_solutions", "independent_solutions", "test_plan");
    private final String prior;
    private String latest;

    public ProblemCheckpoint(String prior) { this.prior = prior; }
    public String prior() { return prior; }
    public String latest() { return latest; }
    public void finish(String value) { latest = value; }

    public static String encode(ObjectMapper json, JsonNode node) {
        if (node == null || !node.isObject() || node.size() != 2 || !node.path("version").isInt()
                || node.path("version").asInt() != 1) return null;
        var artifacts = node.path("artifacts");
        if (!artifacts.isObject() || artifacts.isEmpty() || artifacts.size() > STAGES.size()) return null;
        for (String name : artifacts.propertyNames()) {
            var entry = artifacts.path(name);
            if (!STAGES.contains(name) || !entry.isObject() || entry.size() != 3
                    || !entry.path("input").asText("").matches("[0-9a-f]{64}")
                    || !entry.path("output").asText("").matches("[0-9a-f]{64}")
                    || !entry.path("value").isObject()) return null;
        }
        byte[] bytes = json.writeValueAsBytes(node);
        return bytes.length <= MAX_BYTES ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8) : null;
    }
}
