package com.example.problem.service;

import com.example.pojo.dto.SaveProblemDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemDifficulty;
import com.example.pojo.vo.ProblemAdminSummaryVO;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemSummaryVO;
import com.example.pojo.vo.ProblemSampleVO;

import java.util.List;

public interface ProblemService {
    List<ProblemSummaryVO> listProblems();
    List<ProblemSummaryVO> listProblems(String keyword, ProblemDifficulty difficulty);
    ProblemDetailVO getProblemDetail(String problemKey);
    List<ProblemAdminSummaryVO> listProblemsForManagement();
    ProblemAdminVO getProblemForManagement(String problemKey);
    ProblemAdminVO createProblem(SaveProblemDTO request);
    ProblemAdminVO createProblemDraft(SaveProblemDTO request);
    boolean publishProblem(String problemKey);
    boolean isPublished(ProblemEntity problem);
    void addSampleCases(String problemKey, List<ProblemSampleVO> samples);
    ProblemAdminVO updateProblem(String problemKey, SaveProblemDTO request);
    void archiveProblem(String problemKey);
    ProblemAdminVO restoreProblem(String problemKey);
    ProblemEntity getProblemEntity(String problemKey);
    ProblemEntity getProblemEntityIncludingArchived(String problemKey);
    /** Reads and locks the current row, including archived problems, within the caller's transaction. */
    ProblemEntity lockCurrentProblem(String problemKey);
    /** Locks the problem row for the current transaction and returns the latest state. */
    ProblemEntity lockProblemForUpdate(String problemKey);
    List<TestCaseEntity> listTestCases(Long problemId);
    boolean supports(ProblemEntity problem, Language language);
    boolean hasActiveReferenceSolution(Long problemId);
    void requireActiveReferenceSolution(ProblemEntity problem);
}
