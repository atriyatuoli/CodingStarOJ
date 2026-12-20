package com.example.problem.ai;

import com.example.common.exception.BusinessException;

/** Local sandbox verdict. Never put diagnostics, inputs or outputs in a stage event. */
public final class ReferenceFailure extends BusinessException {
    public enum Reason { COMPILE, TIME, MEMORY, OUTPUT, RUNTIME, MISMATCH, UNAVAILABLE }
    public enum Scope { BUILD, SAMPLE, HIDDEN }
    public record Target(String language, String role, Scope scope, Reason reason) {
        public String rule() {
            return "REF_" + language + "_" + role + "_" + scope + "_" + reason;
        }
    }

    private final Scope scope;
    private final Reason reason;

    public ReferenceFailure(String message, Scope scope, Reason reason) {
        super(reason == Reason.UNAVAILABLE ? 503 : 422, message);
        this.scope = scope;
        this.reason = reason;
    }

    public Target target(AiProblemGenerationAgentClient.GeneratedSolution solution) {
        return new Target(solution.language(), solution.role(), scope, reason);
    }

    public static final class CrossCheck extends BusinessException {
        public final Target target;

        public CrossCheck(Target target) {
            super(422, target.rule());
            this.target = target;
        }

        public CrossCheck(ReferenceFailure failure, Target target) {
            super(failure.getCode(), target.rule());
            this.target = target;
        }
    }
}
