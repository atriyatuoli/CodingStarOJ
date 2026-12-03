package com.example.problem.service;

import com.example.pojo.dto.SaveProblemDTO;
import com.example.pojo.vo.ProblemAdminVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@RequiredArgsConstructor
public class ProblemAdminCommands {
    private final ProblemService problems;
    private final ProblemQueryService queries;

    public ProblemAdminVO create(SaveProblemDTO request) {
        return withMetadata(problems.createProblem(request));
    }

    public ProblemAdminVO update(String problemKey, SaveProblemDTO request) {
        return withMetadata(problems.updateProblem(problemKey, request));
    }

    public ProblemAdminVO restore(String problemKey) {
        return withMetadata(problems.restoreProblem(problemKey));
    }

    private ProblemAdminVO withMetadata(ProblemAdminVO problem) {
        queries.enrichAdmin(problem);
        return problem;
    }
}
