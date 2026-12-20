package com.example.problem.ai.task;

import com.example.pojo.vo.AiProblemStageVO;
import com.example.problem.ai.ProblemStage;
import java.util.concurrent.TimeUnit;

/** A single pass over a candidate. Only confirmed work advances a counter. */
public final class QualityChecks implements AutoCloseable {
    public enum Step {
        DRAFT_WAIT, DRAFT_STD_BUILD, DRAFT_STD_RUN, DRAFT_ALT_BUILD, DRAFT_ALT_RUN,
        GENERATE_INPUTS, MATERIALIZE, INPUT_VALIDATION, TEST_DATA_CHECK, DIFFERENTIAL_CHECK
    }

    private final AiTaskStore store;
    private final AiTaskClaim claim;
    private final int round;
    private Step step;
    private long startedMs;
    private long startedNs;
    private int completed;
    private int total;
    private String failureRule;

    public QualityChecks(AiTaskStore store, AiTaskClaim claim, int round) {
        this.store = store;
        this.claim = claim;
        this.round = round;
    }

    public void start(Step next, int count) {
        if (step != null || count < 1) throw new IllegalStateException("Invalid quality step");
        step = next;
        startedMs = System.currentTimeMillis();
        startedNs = System.nanoTime();
        completed = 0;
        total = count;
        emit("STARTED");
    }

    public void advance() {
        if (step == null || completed >= total) throw new IllegalStateException("Invalid quality count");
        completed++;
        if (completed < total) emit("PROGRESS");
    }

    public void finish() {
        if (step == null || completed != total) throw new IllegalStateException("Incomplete quality check");
        emit("COMPLETED");
        step = null;
    }

    public void referenceFailed(com.example.problem.ai.ReferenceFailure.Target target) {
        if (step != Step.DIFFERENTIAL_CHECK) throw new IllegalStateException("Not a cross-check");
        failureRule = target.rule();
    }

    @Override public void close() {
        if (step != null) emit("FAILED");
    }

    private void emit(String status) {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs);
        store.recordQuality(claim, new ProblemStage(step.name(), status, startedMs, elapsed,
                failureRule, null, null, null, null, new AiProblemStageVO.Quality(round, completed, total), null));
    }
}
