package com.example.pojo.vo;

/** Contest display identity only, including archived problems retained in historical contests. */
public record ProblemCatalogEntryVO(Long problemId, String problemKey, String title) {
}
