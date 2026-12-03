package com.example.problem.service;

import com.example.pojo.entity.AiTestInputCandidateEntity;
import com.example.pojo.entity.ProblemEntity;

import java.util.List;

public interface DiscriminationScoringService {
    void score(ProblemEntity problem, List<AiTestInputCandidateEntity> candidates);
}
