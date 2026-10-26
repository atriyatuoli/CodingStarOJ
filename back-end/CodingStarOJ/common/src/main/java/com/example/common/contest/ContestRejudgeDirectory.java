package com.example.common.contest;

import java.util.List;

/** Fixed problem data crosses this boundary by version; the contest owner never captures it. */
public interface ContestRejudgeDirectory {
    void enqueue(Long problemId, String evaluationVersion, List<Long> contestIds);
}
