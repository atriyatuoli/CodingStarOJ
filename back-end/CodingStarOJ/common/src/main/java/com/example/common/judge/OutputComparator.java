package com.example.common.judge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class OutputComparator {
    public boolean matches(String actual, String expected) {
        return normalize(actual).equals(normalize(expected));
    }

    private List<String> normalize(String value) {
        if (value == null || value.isEmpty()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>(TestCaseInputNormalizer.normalizeLineEndings(value)
                .lines()
                .map(this::stripTrailingWhitespace)
                .toList());
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    private String stripTrailingWhitespace(String value) {
        int index = value.length();
        while (index > 0 && Character.isWhitespace(value.charAt(index - 1))) {
            index--;
        }
        return value.substring(0, index);
    }
}
