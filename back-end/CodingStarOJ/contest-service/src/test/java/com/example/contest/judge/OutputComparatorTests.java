package com.example.contest.judge;

import com.example.common.judge.OutputComparator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OutputComparatorTests {
    private final OutputComparator comparator = new OutputComparator();

    @Test
    void ignoresTrailingWhitespacePerLineAndFinalBlankLines() {
        assertThat(comparator.matches("1 2   \n3\n\n", "1 2\n3   \n")).isTrue();
    }

    @Test
    void keepsInternalWhitespaceSignificant() {
        assertThat(comparator.matches("1  2\n", "1 2\n")).isFalse();
    }
}
