package com.example.problem.service;

import com.example.pojo.vo.AiProblemStageVO;

import java.util.List;

public interface ProblemStageStreamService {
    record State(String status, String stage, int eventCount) {}
    record Snapshot(State state, boolean changed, boolean terminal, List<AiProblemStageVO> stages) {}

    void requireOwner(String id, long owner);

    /** A null result revokes the stream. An unchanged result carries no stages. */
    Snapshot poll(String id, long owner, State previous, int cursor);
}
