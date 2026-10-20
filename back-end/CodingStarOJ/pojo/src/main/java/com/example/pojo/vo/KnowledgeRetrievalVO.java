package com.example.pojo.vo;

import java.util.List;

/** Bounded references used by the test-input workflow; contains no retrieved document text. */
public record KnowledgeRetrievalVO(
        String version,
        String mode,
        String status,
        long durationMs,
        int contextChars,
        List<Source> sources
) {
    public record Source(String id, String title, String source, String revision, double score) {
    }
}
