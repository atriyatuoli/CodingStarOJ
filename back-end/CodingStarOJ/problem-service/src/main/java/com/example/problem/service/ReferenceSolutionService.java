package com.example.problem.service;

import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;

import java.util.List;

public interface ReferenceSolutionService {
    List<ExpectedOutput> deriveExpectedOutputs(
            ProblemEntity problem,
            List<AiTestInputCandidateEntity> candidates
    );

    GeneratedExpectedOutput generateExpectedOutput(ProblemEntity problem, String inputData);

    ReferenceValidationResult validateExpectedOutput(
            ProblemEntity problem,
            String inputData,
            String expectedOutput
    );

    String activeSolutionFingerprint(Long problemId);

    default List<Integer> promote(String generationId, ProblemEntity problem, List<AiTestInputCandidateEntity> candidates) {
        return promote(generationId,problem,candidates,null).getCaseIndexes();
    }
    com.example.pojo.vo.PromoteAiTestInputVO promote(String generationId,ProblemEntity problem,List<AiTestInputCandidateEntity> candidates,String operationId);

    record ExpectedOutput(
            String candidateId,
            String expectedOutput,
            String validationStatus,
            String solutionAgreement,
            String oracleFingerprint,
            String detail
    ) {
    }

    record GeneratedExpectedOutput(
            boolean ready,
            String expectedOutput,
            String oracleFingerprint,
            String status,
            String solutionAgreement,
            String detail
    ) {
    }

    record ReferenceValidationResult(
            boolean valid,
            String oracleFingerprint,
            String status,
            String detail
    ) {
    }
}
