package com.example.problem.service;

import com.example.pojo.vo.ProblemPersonalStatusVO;

import java.util.List;
import java.util.Map;

public interface ProblemPersonalStateService {
    ProblemPersonalStatusVO status(Long problemId);
    ProblemPersonalStatusVO statusIfAuthenticated(String problemKey);
    /** Called after contest visibility and membership checks; retains problem-state checks. */
    ProblemPersonalStatusVO statusForContest(String problemKey);
    /** Trusted contest adapter supplies the authenticated viewer; no contest callback occurs. */
    ProblemPersonalStatusVO statusForViewer(Long problemId, Long userId);
    Map<Long, ProblemPersonalStatusVO> batchStatus(List<Long> problemIds);
    ProblemPersonalStatusVO favorite(String problemKey);
    ProblemPersonalStatusVO unfavorite(String problemKey);
    void requireAuthenticatedForFilter();
}
