package com.example.pojo.vo;

import com.example.pojo.enums.Language;

import java.util.List;

/** Problem-owned facts only; visibility and contest admission remain the caller's responsibility. */
public record ProblemFactsVO(Long problemId, String problemKey, boolean archived,
                             String publicationStatus, List<Language> supportedLanguages,
                             boolean referenceSolutionReady) {
    public ProblemFactsVO {
        supportedLanguages = List.copyOf(supportedLanguages);
    }
}
