package com.example.judge.gojudge;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoJudgeResultTests {
    private static final ObjectMapper JSON = new ObjectMapper();

    private ObjectNode result(String status) {
        var node = JSON.createObjectNode().put("status", status).put("exitStatus", 0)
                .put("time", 1000001).put("runTime", 1200001).put("memory", 1025);
        node.putObject("files").put("stdout", "42").put("stderr", "");
        return node;
    }

    @Test
    void roundsUpForDisplayButComparesOriginalLimits() {
        var execution = GoJudgeResult.parse(result("Accepted"));
        var run = execution.toRun(1000001, 1200001, 1025);
        assertThat(run.cpuTimeUs()).isEqualTo(1001);
        assertThat(run.timeMs()).isEqualTo(2);
        assertThat(run.wallTimeUs()).isEqualTo(1201);
        assertThat(run.memoryKb()).isEqualTo(2);
        assertThat(run.memoryExceeded() || run.timedOut()).isFalse();
        assertThat(execution.toRun(1000000, 1200001, 1025).timedOut()).isTrue();
        assertThat(execution.toRun(1000001, 1200000, 1025).timedOut()).isTrue();
        assertThat(execution.toRun(1000001, 1200001, 1024).memoryExceeded()).isTrue();
    }

    @Test
    void translatesSandboxLimitsAndAbnormalExit() {
        assertThat(GoJudgeResult.parse(result("Time Limit Exceeded")).toRun(2000000, 2000000, 4096).timedOut()).isTrue();
        assertThat(GoJudgeResult.parse(result("Memory Limit Exceeded")).toRun(2000000, 2000000, 4096).memoryExceeded()).isTrue();
        var overflow = result("Output Limit Exceeded").put("error", "Output Limit Exceeded");
        overflow.putArray("fileError").addObject().put("name", "stdout");
        var output = GoJudgeResult.parse(overflow).toRun(2000000, 2000000, 4096);
        assertThat(output.outputExceeded()).isTrue();
        assertThat(output.stdout()).isEmpty();
        var signal = GoJudgeResult.parse(result("Signalled").put("exitStatus", 11)).toRun(2000000, 2000000, 4096);
        assertThat(signal.signal()).isEqualTo(11);
        assertThat(signal.exitCode()).isNotZero();
    }

    @Test
    void refusesToInventMetricsOrStudentVerdicts() {
        for (String status : new String[]{"File Error", "Internal Error", "unknown", "Nonzero Exit Status"}) {
            assertThatThrownBy(() -> GoJudgeResult.parse(result(status))).isInstanceOf(IllegalStateException.class);
        }
        for (String key : new String[]{"memory", "time", "runTime", "exitStatus", "files"}) {
            var bad = result("Accepted");
            bad.remove(key);
            assertThatThrownBy(() -> GoJudgeResult.parse(bad)).isInstanceOf(IllegalStateException.class);
        }
    }
}
