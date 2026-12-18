package com.example.common.aigen;

import java.util.List;
import java.util.Locale;

/**
 * Small, deliberately boring description of a problem's standard input.
 *
 * <p>An empty {@code lines} list describes a problem with no standard input.
 * For line repetition, {@code 1} means exactly one line, {@code n} means one
 * or more lines, and {@code *} means zero or more lines. The validator only
 * enforces constraints represented by these line and token rules. Entries in
 * {@code semanticRules} are retained for a separate semantic validator and are
 * never considered verified by deterministic validation.</p>
 */
public record InputSpec(
        List<LineRule> lines,
        Integer maxTotalTokens,
        Integer maxBytes,
        List<String> semanticRules,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Integer version
) {
    public InputSpec(List<LineRule> lines, Integer maxTotalTokens, Integer maxBytes, List<String> semanticRules) {
        this(lines, maxTotalTokens, maxBytes, semanticRules, null);
    }
    public static final int MAX_LINES = 64;
    public static final int MAX_TOKENS_PER_LINE = 64;
    public static final int MAX_TOTAL_TOKEN_RULES = 512;
    public static final int MAX_SEMANTIC_RULES = 64;
    public static final int MAX_SEMANTIC_RULE_LENGTH = 500;

    public InputSpec {
        lines = lines == null ? List.of() : List.copyOf(lines);
        semanticRules = semanticRules == null ? List.of() : List.copyOf(semanticRules);
        if (lines.size() > MAX_LINES) {
            throw new IllegalArgumentException("InputSpec contains too many line rules");
        }
        int totalTokenRules = 0;
        if (version != null && version != 1 && version != 2) {
            throw new IllegalArgumentException("Unsupported InputSpec version");
        }
        boolean fixed = true;
        var names = new java.util.HashSet<String>();
        for (LineRule line : lines) {
            if (line == null) {
                throw new IllegalArgumentException("InputSpec line rules must not contain null");
            }
            totalTokenRules += line.tokens().size();
            fixed &= line.repeat().equals("1");
            for (TokenRule token : line.tokens()) {
                if (token.name() == null && token.countRef() == null) continue;
                if (!fixed || !Integer.valueOf(2).equals(version)) {
                    throw new IllegalArgumentException("Bindings require a fixed V2 prefix");
                }
                if (token.countRef() != null && (line.tokens().size() != 1 || token.name() != null
                        || !names.contains(token.countRef()))) {
                    throw new IllegalArgumentException("Invalid InputSpec countRef");
                }
                if (token.name() != null && (!token.name().matches("[A-Za-z][A-Za-z0-9_]{0,31}")
                        || !(token.type().equals("INT") || token.type().equals("LONG")) || !names.add(token.name()))) {
                    throw new IllegalArgumentException("Invalid InputSpec integer binding");
                }
            }
        }
        if (totalTokenRules > MAX_TOTAL_TOKEN_RULES) {
            throw new IllegalArgumentException("InputSpec contains too many token rules");
        }
        if (semanticRules.size() > MAX_SEMANTIC_RULES
                || semanticRules.stream().anyMatch(
                rule -> rule == null || rule.isBlank() || rule.length() > MAX_SEMANTIC_RULE_LENGTH
        )) {
            throw new IllegalArgumentException("InputSpec semantic rules are invalid or too many");
        }
        if (maxTotalTokens != null && maxTotalTokens < 0) {
            throw new IllegalArgumentException("maxTotalTokens must be non-negative");
        }
        if (maxBytes != null && maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be non-negative");
        }
    }

    public record LineRule(String repeat, List<TokenRule> tokens) {
        public LineRule {
            repeat = repeat == null ? "1" : repeat.trim().toLowerCase(Locale.ROOT);
            if (!repeat.equals("1") && !repeat.equals("n") && !repeat.equals("*")) {
                throw new IllegalArgumentException("Unsupported line repeat: " + repeat);
            }
            tokens = tokens == null ? List.of() : List.copyOf(tokens);
            if (tokens.size() > MAX_TOKENS_PER_LINE
                    || tokens.stream().anyMatch(token -> token == null)) {
                throw new IllegalArgumentException("InputSpec line tokens are invalid or too many");
            }
        }
    }

    public record TokenRule(String type, Long min, Long max,
                            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String name,
                            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String countRef) {
        public TokenRule(String type, Long min, Long max) {
            this(type, min, max, null, null);
        }
        public TokenRule {
            type = type == null ? "STRING" : type.trim().toUpperCase(Locale.ROOT);
            if (!type.equals("INT") && !type.equals("LONG")
                    && !type.equals("FLOAT") && !type.equals("STRING")) {
                throw new IllegalArgumentException("Unsupported token type: " + type);
            }
            if (min != null && max != null && min > max) {
                throw new IllegalArgumentException("Token minimum exceeds maximum");
            }
        }
    }
}
