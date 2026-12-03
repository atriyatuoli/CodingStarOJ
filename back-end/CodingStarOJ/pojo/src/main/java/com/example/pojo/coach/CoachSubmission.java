package com.example.pojo.coach;

import com.example.pojo.enums.Language;

/** The submission owner releases only the facts needed for an authorized coach session. */
public record CoachSubmission(Long userId, Long problemId, String evaluationVersion, String sourceCode, Language language) {
    @Override public String toString() { return "CoachSubmission[problemId=" + problemId + "]"; }
}
