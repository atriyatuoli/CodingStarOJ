package com.example.problem.service.impl;

import com.example.common.judge.CaseFiles;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemTestCaseMutationService;
import com.example.problem.service.ReferenceSolutionService;
import com.example.problem.service.TestCaseIndexAllocator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class ProblemTestCaseMutationServiceImpl implements ProblemTestCaseMutationService {
    private final ProblemMapper problemMapper;
    private final TestCaseMapper testCaseMapper;
    private final ReferenceSolutionService referenceSolutionService;
    private final TestCaseIndexAllocator testCaseIndexAllocator;
    private final ContestVisibilityService contestVisibilityService;
    private final com.example.problem.domain.change.ProblemEvaluationChanges changes;

    public ProblemTestCaseMutationServiceImpl(
            ProblemMapper problemMapper,
            TestCaseMapper testCaseMapper,
            ReferenceSolutionService referenceSolutionService,
            TestCaseIndexAllocator testCaseIndexAllocator,
            ContestVisibilityService contestVisibilityService,
            com.example.problem.domain.change.ProblemEvaluationChanges changes
    ) {
        this.problemMapper = problemMapper;
        this.testCaseMapper = testCaseMapper;
        this.referenceSolutionService = referenceSolutionService;
        this.testCaseIndexAllocator = testCaseIndexAllocator;
        this.contestVisibilityService = contestVisibilityService;
        this.changes=changes;
    }

    @Transactional
    @Override
    public ProblemTestCaseAdminVO create(ProblemEntity problem, String inputData, String expectedOutput,
            String oracleFingerprint, String operationId) {
        return create(problem, inputData, expectedOutput, oracleFingerprint, operationId, false);
    }

    @Transactional
    @Override
    public ProblemTestCaseAdminVO create(
            ProblemEntity problem,
            String inputData,
            String expectedOutput,
            String oracleFingerprint,
            String operationId,
            boolean authoredOutput
    ) {
        ProblemEntity current = lockProblem(problem.getId());
        var request=changes.request(current.getId(),"CREATE_CASE",operationId,authoredOutput ? List.of(inputData,expectedOutput) : List.of(inputData));
        var replay=changes.replay(current.getId(),request,ProblemTestCaseAdminVO.class);
        if (replay!=null) return replay;
        ensureWritable(current);
        ensureFingerprint(current.getId(), oracleFingerprint, authoredOutput);
        ensureNoDuplicate(current.getId(), inputData, null);

        int caseIndex = testCaseIndexAllocator.allocate(current.getId(), 1).getFirst();
        TestCaseEntity entity = new TestCaseEntity();
        entity.setProblemId(current.getId());
        entity.setCaseIndex(caseIndex);
        entity.setInputData(CaseFiles.store(inputData, CaseFiles.INPUT));
        entity.setExpectedOutput(CaseFiles.store(expectedOutput, CaseFiles.OUTPUT));
        entity.setSample(false);
        entity.setCreatedAt(java.time.LocalDateTime.now());
        var target=new java.util.ArrayList<>(listCases(current.getId()));
        target.add(entity);
        var view=toView(entity);
        view.setOperation(changes.stageCases(current,"CREATE_CASE",target,request));
        return changes.remember(request,view);
    }

    @Transactional
    @Override
    public ProblemTestCaseAdminVO update(ProblemEntity problem, int caseIndex, String inputData, String expectedOutput,
            String oracleFingerprint, String operationId) {
        return update(problem, caseIndex, inputData, expectedOutput, oracleFingerprint, operationId, false);
    }

    @Transactional
    @Override
    public ProblemTestCaseAdminVO update(
            ProblemEntity problem,
            int caseIndex,
            String inputData,
            String expectedOutput,
            String oracleFingerprint,
            String operationId,
            boolean authoredOutput
    ) {
        ProblemEntity current = lockProblem(problem.getId());
        var request=changes.request(current.getId(),"UPDATE_CASE",operationId,authoredOutput ? List.of(caseIndex,inputData,expectedOutput) : List.of(caseIndex,inputData));
        var replay=changes.replay(current.getId(),request,ProblemTestCaseAdminVO.class);
        if (replay!=null) return replay;
        ensureWritable(current);
        ensureFingerprint(current.getId(), oracleFingerprint, authoredOutput);
        TestCaseEntity entity = findCase(current.getId(), caseIndex);
        if (Boolean.TRUE.equals(entity.getSample())) {
            throw new BusinessException(409, "Sample test cases are managed by the problem sample");
        }
        ensureNoDuplicate(current.getId(), inputData, caseIndex);
        entity.setInputData(CaseFiles.store(inputData, CaseFiles.INPUT));
        entity.setExpectedOutput(CaseFiles.store(expectedOutput, CaseFiles.OUTPUT));
        var target=new java.util.ArrayList<>(listCases(current.getId()));
        target.replaceAll(row -> row.getCaseIndex().equals(caseIndex) ? entity : row);
        var view=toView(entity);
        view.setOperation(changes.stageCases(current,"UPDATE_CASE",target,request));
        return changes.remember(request,view);
    }

    @Transactional
    @Override
    public com.example.pojo.vo.ProblemEvaluationChangeVO delete(ProblemEntity problem, int caseIndex, String operationId) {
        ProblemEntity current = lockProblem(problem.getId());
        var request=changes.request(current.getId(),"DELETE_CASE",operationId,List.of(caseIndex));
        var replay=changes.replayOperation(current.getId(),request);
        if (replay!=null) return replay;
        ensureWritable(current);
        TestCaseEntity entity = findCase(current.getId(), caseIndex);
        if (Boolean.TRUE.equals(entity.getSample())) {
            throw new BusinessException(409, "Sample test cases are managed by the problem sample");
        }
        return changes.stageCases(current,"DELETE_CASE",listCases(current.getId()).stream()
                .filter(row -> !row.getCaseIndex().equals(caseIndex)).toList(),request);
    }

    private ProblemEntity lockProblem(Long problemId) {
        if (problemMapper.lockById(problemId) == null) throw new BusinessException(404, "Problem not found");
        ProblemEntity current = problemMapper.selectById(problemId);
        if (current == null) throw new BusinessException(404, "Problem not found");
        return current;
    }

    private TestCaseEntity findCase(Long problemId, int caseIndex) {
        TestCaseEntity result = testCaseMapper.selectOne(Wrappers.<TestCaseEntity>lambdaQuery()
                .eq(TestCaseEntity::getProblemId, problemId)
                .eq(TestCaseEntity::getCaseIndex, caseIndex));
        if (result == null) throw new BusinessException(404, "Test case not found");
        return result;
    }

    private void ensureFingerprint(Long problemId, String expectedFingerprint, boolean authoredOutput) {
        String currentFingerprint = referenceSolutionService.activeSolutionFingerprint(problemId);
        if (!authoredOutput && currentFingerprint.isBlank()) {
            throw new BusinessException(409, "No active reference solution is configured");
        }
        if (expectedFingerprint == null || !expectedFingerprint.equals(currentFingerprint)) {
            throw new BusinessException(409,
                    "Reference solution changed while the test case was being validated; try again");
        }
    }

    private void ensureNoDuplicate(Long problemId, String inputData, Integer excludedCaseIndex) {
        String canonical = TestCaseInputNormalizer.canonicalizeForDuplicateCheck(inputData);
        boolean duplicate = listCases(problemId).stream()
                .filter(item -> excludedCaseIndex == null || !excludedCaseIndex.equals(item.getCaseIndex()))
                .map(CaseFiles::input)
                .map(TestCaseInputNormalizer::canonicalizeForDuplicateCheck)
                .anyMatch(canonical::equals);
        if (duplicate) throw new BusinessException(409, "Test input duplicates an existing judge case");
    }

    private List<TestCaseEntity> listCases(Long problemId) {
        return testCaseMapper.selectList(Wrappers.<TestCaseEntity>lambdaQuery()
                .eq(TestCaseEntity::getProblemId, problemId)
                .orderByAsc(TestCaseEntity::getCaseIndex));
    }

    private void ensureWritable(ProblemEntity problem) {
        contestVisibilityService.requireEvaluationWritable(problem.getId());
        if (Boolean.TRUE.equals(problem.getArchived())) {
            throw new BusinessException(409, "Archived problems are read-only");
        }
    }

    private ProblemTestCaseAdminVO toView(TestCaseEntity entity) {
        ProblemTestCaseAdminVO view = new ProblemTestCaseAdminVO();
        view.setCaseIndex(entity.getCaseIndex());
        view.setInputData(entity.getInputData());
        view.setExpectedOutput(entity.getExpectedOutput());
        if (!Boolean.TRUE.equals(entity.getSample()) && (CaseFiles.referenced(entity.getInputData())
                || CaseFiles.referenced(entity.getExpectedOutput()))) {
            view.describeFiles(CaseFiles.bytes(entity.getInputData()), CaseFiles.bytes(entity.getExpectedOutput()));
        }
        view.setSample(Boolean.TRUE.equals(entity.getSample()));
        view.setCreatedAt(entity.getCreatedAt());
        return view;
    }
}
