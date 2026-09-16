package com.example.server.service;

import com.example.pojo.dto.ProblemListQuery;
import com.example.pojo.vo.ProblemAdminSummaryVO;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemSummaryVO;

import java.util.List;

public interface ProblemQueryService {
    List<ProblemSummaryVO> list(ProblemListQuery query);
    ProblemDetailVO getDetail(String problemKey);
    void enrichAdmin(ProblemAdminVO problem);
    void enrichAdminSummary(ProblemAdminSummaryVO problem);
}
