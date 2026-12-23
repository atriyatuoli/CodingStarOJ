package com.example.problem.service.impl;

import com.example.common.exception.BusinessException;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.problem.ai.task.AiTaskStore;
import com.example.problem.service.ProblemStageStreamService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class ProblemStageStreamServiceImpl implements ProblemStageStreamService {
    private static final Set<String> ACTIVE = Set.of("QUEUED", "GENERATING", "VALIDATING");
    private final AiTaskStore tasks;
    private final ObjectProvider<UserIdentityDirectory> identities;

    @Override
    public void requireOwner(String id, long owner) {
        if (tasks.ownedProblemStatus(id, owner) == null) throw new BusinessException(404, "Task not found");
    }

    @Override
    public Snapshot poll(String id, long owner, State previous, int cursor) {
        var row = tasks.ownedProblemStatus(id, owner);
        if (row == null) return null;
        var state = new State(row.status(), row.stage(), row.eventCount());
        boolean terminal = !ACTIVE.contains(state.status());
        if (!terminal && state.equals(previous) && cursor == state.eventCount()) {
            return new Snapshot(state, false, false, List.of());
        }
        var stages = tasks.problemStages(id);
        var current = identities.getObject().findIdentity(owner);
        if (current == null || !current.isTeacher() || !current.userId().equals(owner)) return null;
        return new Snapshot(state, true, terminal, stages);
    }
}
