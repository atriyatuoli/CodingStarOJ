package com.example.problem.ai;

import java.util.Set;
import tools.jackson.databind.JsonNode;
import com.example.pojo.vo.AiProblemStageVO;

/** Only these fields may cross the Agent-to-teacher boundary. */
public record ProblemStage(String stage, String status, long startedMs, long durationMs,
                           String rule, Integer sample, Integer line, Integer expectedTokens, Integer actualTokens,
                           AiProblemStageVO.Quality quality, java.util.List<String> repairTargets) {
    private static final Set<String> TARGETS = Set.of("DRAFT", "SOLUTION_PLAN", "CORRECTNESS_EVIDENCE",
            "VALIDATOR", "SOLUTIONS", "TEST_CASES");
    public ProblemStage(String stage, String status, long startedMs, long durationMs, String rule,
                        Integer sample, Integer line, Integer expectedTokens, Integer actualTokens) {
        this(stage, status, startedMs, durationMs, rule, sample, line, expectedTokens, actualTokens, null, null);
    }
    private static final Set<String> STAGES = Set.of("problem_draft", "statement_samples", "solution_plan",
            "correctness_evidence", "validator", "primary_solutions", "independent_solutions", "test_plan",
            "review", "repair");
    private static final Set<String> RULES = Set.of("TOKEN_COUNT", "TOKEN_VALUE", "LINE_COUNT", "MAX_BYTES",
            "MAX_TOTAL_TOKENS", "EMPTY_INPUT", "INVALID_UTF8", "DUPLICATE_INPUT", "INVALID_SCHEMA",
            "MISSING_EXECUTABLE_EVIDENCE", "MISSING_REPAIR_INPUT_SPEC",
            "REVIEW_TARGETS_MISSING", "REVIEW_INVALID", "REVIEW_ISSUE_TOO_LONG", "REVIEW_CONFLICT",
            "OUTPUT_TRUNCATED", "EMPTY_RESPONSE", "INVALID_ENVELOPE", "INVALID_JSON", "STAGE_FAILED");

    public static java.util.List<ProblemStage> batch(JsonNode rows) {
        if (!rows.isArray() || rows.size() > 128) return java.util.List.of();
        var ordered = new java.util.TreeMap<Integer, ProblemStage>();
        for (var row : rows) {
            Integer index = number(row, "eventIndex", 1, 128);
            var fact = parse(row);
            if (index == null || fact == null) continue;
            var previous = ordered.putIfAbsent(index, fact);
            if (previous != null && !previous.equals(fact)) return java.util.List.of();
        }
        if (!ordered.isEmpty() && ordered.lastKey() != ordered.size()) return java.util.List.of();
        return java.util.List.copyOf(ordered.values());
    }

    private static ProblemStage parse(JsonNode row) {
        String stage = row.path("stage").asText("");
        String status = row.path("status").asText("");
        long start = row.path("startedMs").asLong(-1);
        long duration = row.path("durationMs").asLong(-1);
        if (!STAGES.contains(stage) || !Set.of("STARTED", "COMPLETED", "FAILED", "REUSED", "CHANGES_REQUESTED").contains(status)
                || ("CHANGES_REQUESTED".equals(status) && !"review".equals(stage))
                || !row.path("startedMs").isIntegralNumber() || !row.path("durationMs").isIntegralNumber()
                || start < 1_000_000_000_000L || start > 9_999_999_999_999L || duration < 0 || duration > 7_200_000)
            return null;
        String code = row.path("rule").asText("");
        String rule = !status.equals("FAILED") ? null : RULES.contains(code) ? code : "STAGE_FAILED";
        Integer sample = ("problem_draft".equals(stage) || "statement_samples".equals(stage))
                && rule != null ? number(row, "sample", 1, 5) : null;
        var targets = new java.util.LinkedHashSet<String>();
        var requested = row.path("repairTargets");
        if ("CHANGES_REQUESTED".equals(status) && requested.isArray() && requested.size() <= TARGETS.size()) {
            for (var target : requested) {
                if (target.isTextual() && TARGETS.contains(target.asText())) targets.add(target.asText());
            }
        }
        return new ProblemStage(stage, status, start, duration, rule, sample,
                sample == null ? null : number(row, "line", 1, 1_000_000),
                sample == null ? null : number(row, "expectedTokens", 0, 1_000_000),
                sample == null ? null : number(row, "actualTokens", 0, 1_000_000), null,
                targets.isEmpty() ? null : java.util.List.copyOf(targets));
    }

    private static Integer number(JsonNode row, String field, int min, int max) {
        var value = row.path(field);
        return value.isIntegralNumber() && value.canConvertToInt() && value.asInt() >= min && value.asInt() <= max
                ? value.asInt() : null;
    }

    public AiProblemStageVO view(int sequence, int attempt) {
        return new AiProblemStageVO(sequence, attempt, stage, status, startedMs, durationMs, rule,
                sample, line, expectedTokens, actualTokens, quality, repairTargets);
    }
}
