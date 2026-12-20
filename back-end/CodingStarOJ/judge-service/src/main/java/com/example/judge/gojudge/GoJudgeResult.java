package com.example.judge.gojudge;

import com.example.judge.api.SandboxExecutionService.RunResult;
import tools.jackson.databind.JsonNode;

record GoJudgeResult(String status, int exit, long cpuNs, long wallNs, long bytes, String stdout, String stderr) {
    static GoJudgeResult parse(JsonNode result) {
        String status = result.path("status").asText("");
        switch (status) {
            case "Accepted", "Nonzero Exit Status", "Signalled", "Dangerous Syscall",
                    "Time Limit Exceeded", "Memory Limit Exceeded", "Output Limit Exceeded" -> { }
            default -> throw new IllegalStateException("Unexpected go-judge status");
        }
        // go-judge includes collector errors and a sentinel byte for output overflow.
        boolean overflow = status.equals("Output Limit Exceeded");
        if (!overflow && (!result.path("error").asText("").isEmpty() || !result.path("fileError").isEmpty())) {
            throw new IllegalStateException("go-judge execution or file error");
        }
        long code = number(result, "exitStatus");
        if (code > Integer.MAX_VALUE || status.equals("Accepted") && code != 0
                || status.equals("Nonzero Exit Status") && code == 0) {
            throw new IllegalStateException("Invalid go-judge exit status");
        }
        JsonNode files = result.path("files");
        if (!files.path("stdout").isString() || !files.path("stderr").isString()) {
            throw new IllegalStateException("Missing go-judge output");
        }
        return new GoJudgeResult(status, (int) code, number(result, "time"), number(result, "runTime"),
                number(result, "memory"), overflow ? "" : files.get("stdout").asText(),
                overflow ? "" : files.get("stderr").asText());
    }

    private static long number(JsonNode result, String field) {
        JsonNode value = result.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new IllegalStateException("Missing or invalid go-judge metric: " + field);
        }
        return value.asLong();
    }

    RunResult toRun(long cpuLimit, long wallLimit, long memoryLimit) {
        boolean timeout = status.equals("Time Limit Exceeded") || cpuNs > cpuLimit || wallNs > wallLimit;
        boolean memory = status.equals("Memory Limit Exceeded") || bytes > memoryLimit;
        boolean output = status.equals("Output Limit Exceeded");
        int signal = status.equals("Signalled") ? exit : 0;
        int code = status.equals("Accepted") ? 0 : Math.max(1, exit);
        long us = Math.ceilDiv(cpuNs, 1000L);
        long kb = Math.ceilDiv(bytes, 1024L);
        return new RunResult(timeout, memory, output, code, signal, Math.ceilDiv(us, 1000L), kb,
                stdout, stderr, true, us, us, Math.ceilDiv(wallNs, 1000L), kb, 0, "go-judge-cgroup-v1");
    }
}
