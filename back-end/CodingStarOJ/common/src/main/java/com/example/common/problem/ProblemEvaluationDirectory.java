package com.example.common.problem;

import com.example.pojo.vo.ProblemFactsVO;
import com.example.pojo.vo.ProblemEvaluationVO;

/** Controlled problem facts, independent of public details and submission statistics. */
public interface ProblemEvaluationDirectory {
    ProblemFactsVO getFacts(String problemKey);
    ProblemFactsVO getFactsById(Long problemId);

    ProblemEvaluationVO capture(String problemKey);

    ProblemEvaluationVO getEvaluation(String evaluationVersion);
}
