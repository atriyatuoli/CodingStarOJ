package com.example.common.judge;

public final class ShellQuote {
    private ShellQuote() {
    }

    public static String sq(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("value cannot be null");
        }
        return "'" + raw.replace("'", "'\"'\"'") + "'";
    }
}
