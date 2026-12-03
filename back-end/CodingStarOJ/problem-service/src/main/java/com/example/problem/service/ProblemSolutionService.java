package com.example.problem.service;

import com.example.pojo.dto.SaveProblemSolutionDTO;
import com.example.pojo.vo.ProblemSolutionVO;

import java.util.List;

public interface ProblemSolutionService {
    List<ProblemSolutionVO> list(String problemKey);

    ProblemSolutionVO save(String problemKey, SaveProblemSolutionDTO request);
}
