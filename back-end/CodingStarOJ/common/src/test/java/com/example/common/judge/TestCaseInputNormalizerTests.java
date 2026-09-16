package com.example.common.judge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class TestCaseInputNormalizerTests {
    @Test
    void normalizesAllSupportedLineEndings() {
        assertThat(TestCaseInputNormalizer.normalizeLineEndings("a\r\nb\rc\n"))
                .isEqualTo("a\nb\nc\n");
    }

    @Test
    void canonicalizesOnlyTheTrailingInputWhitespace() {
        assertThat(TestCaseInputNormalizer.canonicalizeForDuplicateCheck("1  2\n\n"))
                .isEqualTo(TestCaseInputNormalizer.canonicalizeForDuplicateCheck("1  2"));
        assertThat(TestCaseInputNormalizer.canonicalizeForDuplicateCheck("1  2"))
                .isNotEqualTo(TestCaseInputNormalizer.canonicalizeForDuplicateCheck("1 2"));
    }

    @Test
    void countsUtf8BytesInsteadOfJavaCharacters() {
        String value = "中文";
        assertThat(TestCaseInputNormalizer.utf8Length(value))
                .isEqualTo(value.getBytes(StandardCharsets.UTF_8).length)
                .isGreaterThan(value.length());
    }

    @Test
    void nullInputHasAnEmptyDeterministicRepresentation() {
        assertThat(TestCaseInputNormalizer.normalizeLineEndings(null)).isEmpty();
        assertThat(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(null)).isEqualTo("\n");
        assertThat(TestCaseInputNormalizer.utf8Length(null)).isZero();
    }
}
