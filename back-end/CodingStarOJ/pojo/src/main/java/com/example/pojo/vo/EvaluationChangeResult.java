package com.example.pojo.vo;

/** Mutation receipts keep their reserved result and refresh the durable operation progress. */
public interface EvaluationChangeResult {
    void setOperation(ProblemEvaluationChangeVO operation);
}
