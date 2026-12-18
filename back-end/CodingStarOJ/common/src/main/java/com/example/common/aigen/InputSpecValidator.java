package com.example.common.aigen;

import java.math.BigDecimal;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.example.common.judge.TestCaseInputNormalizer;

/**
 * Pure deterministic validation for the compact {@link InputSpec} format.
 * An empty result only confirms the constraints represented by the DSL;
 * {@link InputSpec#semanticRules()} are deliberately not evaluated here.
 */
public final class InputSpecValidator {
    private static final java.util.regex.Pattern TOKEN = java.util.regex.Pattern.compile("\\S+");

    private InputSpecValidator() {
    }

    public static List<Violation> validate(String input, InputSpec spec) {
        List<Violation> violations = new ArrayList<>();
        if (spec == null) {
            violations.add(new Violation("SPEC_MISSING", "$", "Input specification is missing"));
            return violations;
        }
        if (input == null) {
            violations.add(new Violation("INPUT_MISSING", "$", "Input is missing"));
            return violations;
        }
        if (!isValidUtf8(input)) {
            violations.add(new Violation("INVALID_UTF8", "$", "Input is not valid UTF-8 text"));
            return violations;
        }

        int byteLength = TestCaseInputNormalizer.utf8Length(input);
        if (spec.maxBytes() != null && byteLength > spec.maxBytes()) {
            violations.add(new Violation(
                    "MAX_BYTES",
                    "$",
                    "Input is " + byteLength + " bytes; maximum is " + spec.maxBytes()
            ));
        }

        if (input.isEmpty() && minimumLines(spec.lines(), 0) > 0) {
            violations.add(new Violation("EMPTY_INPUT", "$", "Input is empty but required line rules are present"));
            return List.copyOf(violations);
        }

        List<String> lines = logicalLines(input);
        long totalTokens = 0;
        for (var line : lines) {
            var matcher = TOKEN.matcher(line.trim());
            while (matcher.find()) totalTokens++;
        }
        if (spec.maxTotalTokens() != null && totalTokens > spec.maxTotalTokens()) {
            violations.add(new Violation(
                    "MAX_TOTAL_TOKENS",
                    "$",
                    "Input has " + totalTokens + " tokens; maximum is " + spec.maxTotalTokens()
            ));
        }
        if (Integer.valueOf(2).equals(spec.version())) {
            validateBoundLines(lines, spec.lines(), violations);
        } else {
            validateLines(lines, spec.lines(), violations);
        }
        return List.copyOf(violations);
    }

    private static void validateBoundLines(List<String> lines, List<InputSpec.LineRule> rules,
                                           List<Violation> violations) {
        var bindings = new java.util.HashMap<String, Long>();
        int i = 0;
        while (i < rules.size() && i < lines.size() && rules.get(i).repeat().equals("1")) {
            var tokens = rules.get(i).tokens();
            String ref = tokens.isEmpty() ? null : tokens.getFirst().countRef();
            if (ref != null) {
                long expected = bindings.get(ref);
                var values = TOKEN.matcher(lines.get(i).trim());
                long count = 0;
                Violation first = null;
                while (values.find()) {
                    if (first == null && count < expected) {
                        first = tokenViolation(values.group(), tokens.getFirst(), "lines[" + i + "].tokens[" + count + "]");
                    }
                    count++;
                }
                if (count != expected) {
                    violations.add(new Violation("TOKEN_COUNT", "lines[" + i + "]",
                            "Expected " + expected + " tokens but found " + count));
                    return;
                }
                if (first != null) {
                    violations.add(first);
                    return;
                }
                i++;
                continue;
            }
            var values = tokenize(lines.get(i));
            long width = tokens.size();
            // Never allocate based on an untrusted input length.
            if (width != values.size()) {
                violations.add(new Violation("TOKEN_COUNT", "lines[" + i + "]",
                        "Expected " + width + " tokens but found " + values.size()));
                return;
            }
            for (int j = 0; j < values.size(); j++) {
                var token = tokens.get(j);
                var violation = tokenViolation(values.get(j), token, "lines[" + i + "].tokens[" + j + "]");
                if (violation != null) {
                    violations.add(violation);
                    return;
                }
                if (token.name() != null) bindings.put(token.name(), Long.parseLong(values.get(j)));
            }
            i++;
        }
        validateLines(lines.subList(i, lines.size()), rules.subList(i, rules.size()), violations);
    }

    private static void validateLines(
            List<String> lines,
            List<InputSpec.LineRule> rules,
            List<Violation> violations
    ) {
        if (rules.isEmpty()) {
            if (!lines.isEmpty()) {
                violations.add(new Violation(
                        "LINE_COUNT",
                        "lines",
                        "Expected no input lines but found " + lines.size()
                ));
            }
            return;
        }
        if (matchesAllLines(lines, rules)) {
            return;
        }

        diagnoseLineMismatch(lines, rules, violations);
    }

    private static boolean matchesAllLines(List<String> lines, List<InputSpec.LineRule> rules) {
        boolean[] previous = new boolean[lines.size() + 1];
        previous[0] = true;

        for (InputSpec.LineRule rule : rules) {
            boolean[] current = new boolean[lines.size() + 1];
            boolean[] lineMatches = new boolean[lines.size()];
            for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
                lineMatches[lineIndex] = matchesLine(lines.get(lineIndex), rule.tokens());
            }

            if (rule.repeat().equals("1")) {
                for (int consumed = 1; consumed <= lines.size(); consumed++) {
                    current[consumed] = previous[consumed - 1] && lineMatches[consumed - 1];
                }
            } else if (rule.repeat().equals("*")) {
                current[0] = previous[0];
                for (int consumed = 1; consumed <= lines.size(); consumed++) {
                    current[consumed] = previous[consumed]
                            || (current[consumed - 1] && lineMatches[consumed - 1]);
                }
            } else {
                for (int consumed = 1; consumed <= lines.size(); consumed++) {
                    current[consumed] = (previous[consumed - 1] || current[consumed - 1])
                            && lineMatches[consumed - 1];
                }
            }
            previous = current;
        }
        return previous[lines.size()];
    }

    private static boolean matchesLine(String line, List<InputSpec.TokenRule> rules) {
        List<String> tokens = tokenize(line);
        if (tokens.size() != rules.size()) {
            return false;
        }
        for (int tokenIndex = 0; tokenIndex < rules.size(); tokenIndex++) {
            if (tokenViolation(tokens.get(tokenIndex), rules.get(tokenIndex), "") != null) {
                return false;
            }
        }
        return true;
    }

    private static void diagnoseLineMismatch(
            List<String> lines,
            List<InputSpec.LineRule> rules,
            List<Violation> violations
    ) {
        int lineIndex = 0;
        for (int ruleIndex = 0; ruleIndex < rules.size(); ruleIndex++) {
            InputSpec.LineRule rule = rules.get(ruleIndex);
            String repeat = rule.repeat();
            if (repeat.equals("1")) {
                if (lineIndex >= lines.size()) {
                    violations.add(new Violation(
                            "LINE_COUNT",
                            "lines[" + ruleIndex + "]",
                            "Expected one line but input ended"
                    ));
                } else {
                    validateLine(lines.get(lineIndex), rule.tokens(), lineIndex, violations);
                    lineIndex++;
                }
                continue;
            }

            int remainingRules = minimumLines(rules, ruleIndex + 1);
            int available = Math.max(0, lines.size() - lineIndex - remainingRules);
            int repetitions = repeat.equals("n") ? Math.max(1, available) : available;
            if (available == 0 && repeat.equals("n")) {
                violations.add(new Violation(
                        "LINE_COUNT",
                        "lines[" + ruleIndex + "]",
                        "Expected at least one repeated line"
                ));
            }
            for (int repetition = 0; repetition < repetitions && lineIndex < lines.size(); repetition++) {
                validateLine(
                        lines.get(lineIndex),
                        rule.tokens(),
                        lineIndex,
                        violations
                );
                lineIndex++;
            }
        }
        if (lineIndex < lines.size()) {
            violations.add(new Violation(
                    "LINE_COUNT",
                    "lines",
                    "Input has " + lines.size() + " lines but the specification consumed " + lineIndex
            ));
        }
    }

    private static List<String> logicalLines(String input) {
        String normalized = TestCaseInputNormalizer.normalizeLineEndings(input);
        String[] rawLines = normalized.split("\n", -1);
        int lastLine = rawLines[rawLines.length - 1].isEmpty() ? rawLines.length - 1 : rawLines.length;
        return List.of(rawLines).subList(0, lastLine);
    }

    private static int minimumLines(List<InputSpec.LineRule> rules, int start) {
        int minimum = 0;
        for (int i = start; i < rules.size(); i++) {
            minimum += rules.get(i).repeat().equals("*") ? 0 : 1;
        }
        return minimum;
    }

    private static void validateLine(
            String line,
            List<InputSpec.TokenRule> rules,
            int lineIndex,
            List<Violation> violations
    ) {
        List<String> tokens = tokenize(line);
        if (tokens.size() != rules.size()) {
            violations.add(new Violation(
                    "TOKEN_COUNT",
                    "lines[" + lineIndex + "]",
                    "Expected " + rules.size() + " tokens but found " + tokens.size()
            ));
            return;
        }
        for (int tokenIndex = 0; tokenIndex < rules.size(); tokenIndex++) {
            String location = "lines[" + lineIndex + "].tokens[" + tokenIndex + "]";
            Violation violation = tokenViolation(tokens.get(tokenIndex), rules.get(tokenIndex), location);
            if (violation != null) {
                violations.add(violation);
            }
        }
    }

    private static Violation tokenViolation(
            String value,
            InputSpec.TokenRule rule,
            String location
    ) {
        try {
            switch (rule.type().toUpperCase(Locale.ROOT)) {
                case "INT" -> {
                    long parsed = Long.parseLong(value);
                    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
                        return new Violation("TYPE", location, "Value is outside INT range");
                    }
                    if (outsideRange(parsed, rule)) {
                        return new Violation("RANGE", location, "Value is outside the allowed range");
                    }
                }
                case "LONG" -> {
                    long parsed = Long.parseLong(value);
                    if (outsideRange(parsed, rule)) {
                        return new Violation("RANGE", location, "Value is outside the allowed range");
                    }
                }
                case "FLOAT" -> {
                    BigDecimal parsed = new BigDecimal(value);
                    if (!Double.isFinite(parsed.doubleValue())) {
                        return new Violation("TYPE", location, "Value is not a finite FLOAT");
                    }
                    if (outsideRange(parsed, rule)) {
                        return new Violation("RANGE", location, "Value is outside the allowed range");
                    }
                }
                case "STRING" -> {
                    long length = value.codePointCount(0, value.length());
                    if ((rule.min() != null && length < rule.min())
                            || (rule.max() != null && length > rule.max())) {
                        return new Violation("RANGE", location, "String length is outside the allowed range");
                    }
                }
                default -> {
                    return new Violation("TYPE", location, "Unsupported token type " + rule.type());
                }
            }
        } catch (NumberFormatException ex) {
            return new Violation("TYPE", location, "Value does not match " + rule.type());
        }
        return null;
    }

    private static boolean outsideRange(
            long value,
            InputSpec.TokenRule rule
    ) {
        return (rule.min() != null && value < rule.min())
                || (rule.max() != null && value > rule.max());
    }

    private static boolean outsideRange(BigDecimal value, InputSpec.TokenRule rule) {
        return (rule.min() != null && value.compareTo(BigDecimal.valueOf(rule.min())) < 0)
                || (rule.max() != null && value.compareTo(BigDecimal.valueOf(rule.max())) > 0);
    }

    private static List<String> tokenize(String line) {
        if (line == null || line.trim().isEmpty()) {
            return List.of();
        }
        return List.of(line.trim().split("\\s+"));
    }

    private static boolean isValidUtf8(String input) {
        try {
            StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(java.nio.CharBuffer.wrap(input));
            return true;
        } catch (CharacterCodingException ex) {
            return false;
        }
    }

    public record Violation(String code, String location, String message) {
    }
}
