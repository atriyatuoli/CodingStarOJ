package com.example.pojo.enums;

public enum ProblemStatementFormat {
    PLAIN,
    MARKDOWN,
    LATEX;

    public static ProblemStatementFormat from(String value) {
        if (value == null || value.isBlank()) return PLAIN;
        for (ProblemStatementFormat format : values()) {
            if (format.name().equalsIgnoreCase(value.trim())) return format;
        }
        return null;
    }
}
