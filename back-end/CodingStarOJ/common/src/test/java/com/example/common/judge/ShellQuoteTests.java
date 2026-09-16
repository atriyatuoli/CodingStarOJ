package com.example.common.judge;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ShellQuoteTests {
    @Test
    void wrapsSimpleValue() {
        assertThat(ShellQuote.sq("/tmp/work")).isEqualTo("'/tmp/work'");
    }

    @Test
    void escapesSingleQuotes() {
        assertThat(ShellQuote.sq("a'b")).isEqualTo("'a'\"'\"'b'");
    }
}
