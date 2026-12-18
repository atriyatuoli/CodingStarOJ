package com.example.problem.service;

import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.vo.ProblemTestCaseAdminVO;

public interface ProblemTestCaseMutationService {
    default ProblemTestCaseAdminVO create(
            ProblemEntity problem,
            String inputData,
            String expectedOutput,
            String oracleFingerprint
    ) { return create(problem,inputData,expectedOutput,oracleFingerprint,null); }
    ProblemTestCaseAdminVO create(ProblemEntity problem,String inputData,String expectedOutput,String oracleFingerprint,String operationId);
    ProblemTestCaseAdminVO create(ProblemEntity problem,String inputData,String expectedOutput,String oracleFingerprint,String operationId,boolean authoredOutput);

    default ProblemTestCaseAdminVO update(
            ProblemEntity problem,
            int caseIndex,
            String inputData,
            String expectedOutput,
            String oracleFingerprint
    ) { return update(problem,caseIndex,inputData,expectedOutput,oracleFingerprint,null); }
    ProblemTestCaseAdminVO update(ProblemEntity problem,int caseIndex,String inputData,String expectedOutput,String oracleFingerprint,String operationId);
    ProblemTestCaseAdminVO update(ProblemEntity problem,int caseIndex,String inputData,String expectedOutput,String oracleFingerprint,String operationId,boolean authoredOutput);

    com.example.pojo.vo.ProblemEvaluationChangeVO delete(ProblemEntity problem, int caseIndex, String operationId);
    default com.example.pojo.vo.ProblemEvaluationChangeVO delete(ProblemEntity problem,int caseIndex) {
        return delete(problem,caseIndex,null);
    }
}
