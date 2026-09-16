package com.example.server.service;

import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.vo.ProblemTestCaseAdminVO;

public interface ProblemTestCaseMutationService {
    ProblemTestCaseAdminVO create(
            ProblemEntity problem,
            String inputData,
            String expectedOutput,
            String oracleFingerprint
    );

    ProblemTestCaseAdminVO update(
            ProblemEntity problem,
            int caseIndex,
            String inputData,
            String expectedOutput,
            String oracleFingerprint
    );

    void delete(ProblemEntity problem, int caseIndex);
}
