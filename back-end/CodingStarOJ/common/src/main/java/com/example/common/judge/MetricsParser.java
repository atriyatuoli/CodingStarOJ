package com.example.common.judge;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public class MetricsParser {
    public Optional<ExecutionMetrics> parse(String output) {
        if (output == null || output.isBlank()) {
            return Optional.empty();
        }
        Map<String, String> values = new HashMap<>();
        for (String line : output.split("\\R")) {
            int equals = line.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            values.put(line.substring(0, equals).trim(), line.substring(equals + 1).trim());
        }
        try {
            if ((!values.containsKey("elapsed_ms") && !values.containsKey("elapsed_seconds"))
                    || !values.containsKey("max_rss_kb")
                    || !values.containsKey("exit_code")) {
                return Optional.empty();
            }
            long elapsedMs = values.containsKey("elapsed_ms")
                    ? Long.parseLong(values.get("elapsed_ms"))
                    : Math.round(Double.parseDouble(values.get("elapsed_seconds")) * 1000);
            return Optional.of(new ExecutionMetrics(
                    elapsedMs,
                    Long.parseLong(values.get("max_rss_kb")),
                    Integer.parseInt(values.get("exit_code"))
            ));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }
}
