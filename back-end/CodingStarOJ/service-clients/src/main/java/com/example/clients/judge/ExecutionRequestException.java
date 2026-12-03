package com.example.clients.judge;

import com.example.judge.api.SandboxExecutionService.ExecutionCall;
import lombok.Getter;

/** Safe transport diagnosis. UNKNOWN never acknowledges termination of remote execution. */
@Getter
public final class ExecutionRequestException extends IllegalStateException {
    public enum Reason { DEADLINE_EXCEEDED, CONNECTION_LOST, INTERRUPTED, INVALID_RESPONSE, REMOTE_FAILURE, CAPACITY_EXHAUSTED }
    public enum RemoteState { NOT_SENT, UNKNOWN }

    private final Reason reason;
    private final RemoteState remoteState;
    private final ExecutionCall call;

    public ExecutionRequestException(Reason reason, RemoteState remoteState, ExecutionCall call) {
        super("Execution request failed: " + reason + "; remote state " + remoteState
                + "; execution=" + call.executionId());
        this.reason = reason;
        this.remoteState = remoteState;
        this.call = call;
    }
}
