package com.example.problem.ai;

import com.example.common.exception.BusinessException;

/** Transport evidence, rather than an error-message match, determines replay safety. */
public class AiAgentCallException extends BusinessException {
    public enum Outcome { NOT_ACCEPTED, UNKNOWN, EXPIRED }
    private final Outcome outcome;

    public AiAgentCallException(int code, String message, Outcome outcome) {
        super(code, message);
        this.outcome = outcome;
    }

    public Outcome outcome() { return outcome; }
}
