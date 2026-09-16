package com.example.common.judge;

import java.nio.charset.StandardCharsets;

/** Shared normalization rules for formal judge inputs and AI-generated inputs. */
public final class TestCaseInputNormalizer {
    private TestCaseInputNormalizer() {
    }

    public static String normalizeLineEndings(String value) {
        if (value == null) return "";
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    /** Canonical form used only for blank/duplicate checks. */
    public static String canonicalizeForDuplicateCheck(String value) {
        return normalizeLineEndings(value).stripTrailing() + "\n";
    }

    public static int utf8Length(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }
}
