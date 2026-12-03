package com.example.problem.service;

import com.example.pojo.dto.ProblemListQuery;
import com.example.pojo.vo.ProblemAdminSummaryVO;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemSummaryVO;

import java.util.List;

public interface ProblemQueryService {
    List<ProblemSummaryVO> list(ProblemListQuery query);
    ProblemDetailVO getDetail(String problemKey);
    /** Reads detail after the caller has checked contest visibility and problem membership. */
    ProblemDetailVO getDetailForContest(String problemKey);
    void enrichAdmin(ProblemAdminVO problem);
    void enrichAdminSummaries(List<ProblemAdminSummaryVO> problems);
}
