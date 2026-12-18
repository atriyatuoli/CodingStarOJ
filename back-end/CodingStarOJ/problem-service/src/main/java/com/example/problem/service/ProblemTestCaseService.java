package com.example.problem.service;

import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.vo.ProblemTestCaseAdminVO;

import java.util.List;

public interface ProblemTestCaseService {
    List<ProblemTestCaseAdminVO> list(String problemKey);
    ProblemTestCaseAdminVO detail(String problemKey, int caseIndex);
    ProblemTestCaseAdminVO create(String problemKey, SaveProblemTestCaseDTO request);
    ProblemTestCaseAdminVO update(String problemKey, int caseIndex, SaveProblemTestCaseDTO request);
    com.example.pojo.vo.ProblemEvaluationChangeVO delete(String problemKey, int caseIndex, String operationId);
    default com.example.pojo.vo.ProblemEvaluationChangeVO delete(String problemKey,int caseIndex) {
        return delete(problemKey,caseIndex,null);
    }
}
