package com.example.common.judge;

import java.nio.charset.StandardCharsets;

public class OutputTruncator {
    public String truncate(String value, int maxBytes) {
        if (value == null) {
            return "";
        }
        if (maxBytes <= 0) {
            return "";
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        int length = Math.min(maxBytes, bytes.length);
        String truncated = new String(bytes, 0, length, StandardCharsets.UTF_8);
        return truncated + "\n...[truncated]";
    }
}
