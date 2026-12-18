package com.example.problem.ai;

import com.example.common.exception.BusinessException;

/** Transport evidence, rather than an error-message match, determines replay safety. */
public class AiAgentCallException extends BusinessException {
    public enum Outcome { NOT_ACCEPTED, UNKNOWN, EXPIRED, REVIEW_FAILED }
    private final Outcome outcome;
    private final RetrievalAudit retrievalAudit;

    public record RetrievalAudit(String json, long durationMs) { }

    public AiAgentCallException(int code, String message, Outcome outcome) {
        this(code, message, outcome, null);
    }

    public AiAgentCallException(int code, String message, Outcome outcome, RetrievalAudit retrievalAudit) {
        super(code, message);
        this.outcome = outcome;
        this.retrievalAudit = retrievalAudit;
    }

    /** A correlated problem-workflow failure. Remote execution may still have incurred charges. */
    public static final class ProblemFailure extends AiAgentCallException {
        private final String diagnostic;

        public ProblemFailure(String stage, String rule) {
            super(502, "Problem generation: " + stage + " / " + rule,
                    "review".equals(stage) && !"PROVIDER_5XX".equals(rule) ? Outcome.REVIEW_FAILED : Outcome.UNKNOWN);
            diagnostic = "AI:" + stage + ":" + rule;
        }

        public String diagnostic() { return diagnostic; }
    }

    public Outcome outcome() { return outcome; }
    public RetrievalAudit retrievalAudit() { return retrievalAudit; }
}
