package com.example.contest.judge;

import com.example.common.judge.ExecutionMetrics;
import com.example.common.judge.MetricsParser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MetricsParserTests {
    private final MetricsParser parser = new MetricsParser();

    @Test
    void parsesMetrics() {
        assertThat(parser.parse("elapsed_ms=37\nmax_rss_kb=18432\nexit_code=0\n"))
                .hasValue(new ExecutionMetrics(37, 18432, 0));
    }

    @Test
    void rejectsIncompleteMetrics() {
        assertThat(parser.parse("elapsed_ms=37\n")).isEmpty();
    }
}
