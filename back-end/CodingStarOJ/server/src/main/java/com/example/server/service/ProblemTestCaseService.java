package com.example.server.service;

import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.vo.ProblemTestCaseAdminVO;

import java.util.List;

public interface ProblemTestCaseService {
    List<ProblemTestCaseAdminVO> list(String problemKey);
    ProblemTestCaseAdminVO create(String problemKey, SaveProblemTestCaseDTO request);
    ProblemTestCaseAdminVO update(String problemKey, int caseIndex, SaveProblemTestCaseDTO request);
    void delete(String problemKey, int caseIndex);
}
