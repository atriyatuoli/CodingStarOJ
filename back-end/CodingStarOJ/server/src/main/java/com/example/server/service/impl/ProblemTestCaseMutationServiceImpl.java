package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.server.mapper.ProblemMapper;
import com.example.server.mapper.TestCaseMapper;
import com.example.server.service.ContestVisibilityService;
import com.example.server.service.ProblemTestCaseMutationService;
import com.example.server.service.ReferenceSolutionService;
import com.example.server.service.TestCaseIndexAllocator;
import org.springframework.context.annotation.Lazy;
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

    /**
     * `@Lazy` 必须标在构造器参数上：ContestVisibilityServiceImpl 间接依赖判题链路，
     * 直接注入会让 Spring 在启动时形成构造器循环依赖。
     */
    public ProblemTestCaseMutationServiceImpl(
            ProblemMapper problemMapper,
            TestCaseMapper testCaseMapper,
            ReferenceSolutionService referenceSolutionService,
            TestCaseIndexAllocator testCaseIndexAllocator,
            @Lazy ContestVisibilityService contestVisibilityService
    ) {
        this.problemMapper = problemMapper;
        this.testCaseMapper = testCaseMapper;
        this.referenceSolutionService = referenceSolutionService;
        this.testCaseIndexAllocator = testCaseIndexAllocator;
        this.contestVisibilityService = contestVisibilityService;
    }

    @Transactional
    @Override
    public ProblemTestCaseAdminVO create(
            ProblemEntity problem,
            String inputData,
            String expectedOutput,
            String oracleFingerprint
    ) {
        ProblemEntity current = lockProblem(problem.getId());
        ensureWritable(current);
        ensureFingerprint(current.getId(), oracleFingerprint);
        ensureNoDuplicate(current.getId(), inputData, null);

        int caseIndex = testCaseIndexAllocator.allocate(current.getId(), 1).getFirst();
        TestCaseEntity entity = new TestCaseEntity();
        entity.setProblemId(current.getId());
        entity.setCaseIndex(caseIndex);
        entity.setInputData(inputData);
        entity.setExpectedOutput(expectedOutput);
        entity.setSample(false);
        entity.setCreatedAt(java.time.LocalDateTime.now());
        testCaseMapper.insert(entity);
        contestVisibilityService.rejudgeProblemSubmissions(current.getId());
        return toView(entity);
    }

    @Transactional
    @Override
    public ProblemTestCaseAdminVO update(
            ProblemEntity problem,
            int caseIndex,
            String inputData,
            String expectedOutput,
            String oracleFingerprint
    ) {
        ProblemEntity current = lockProblem(problem.getId());
        ensureWritable(current);
        ensureFingerprint(current.getId(), oracleFingerprint);
        TestCaseEntity entity = findCase(current.getId(), caseIndex);
        if (Boolean.TRUE.equals(entity.getSample())) {
            throw new BusinessException(409, "Sample test cases are managed by the problem sample");
        }
        ensureNoDuplicate(current.getId(), inputData, caseIndex);
        entity.setInputData(inputData);
        entity.setExpectedOutput(expectedOutput);
        testCaseMapper.updateById(entity);
        contestVisibilityService.rejudgeProblemSubmissions(current.getId());
        return toView(entity);
    }

    @Transactional
    @Override
    public void delete(ProblemEntity problem, int caseIndex) {
        ProblemEntity current = lockProblem(problem.getId());
        ensureWritable(current);
        TestCaseEntity entity = findCase(current.getId(), caseIndex);
        if (Boolean.TRUE.equals(entity.getSample())) {
            throw new BusinessException(409, "Sample test cases are managed by the problem sample");
        }
        testCaseMapper.deleteById(entity.getId());
        contestVisibilityService.rejudgeProblemSubmissions(current.getId());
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

    private void ensureFingerprint(Long problemId, String expectedFingerprint) {
        String currentFingerprint = referenceSolutionService.activeSolutionFingerprint(problemId);
        if (currentFingerprint.isBlank()) {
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
                .map(TestCaseEntity::getInputData)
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
        if (Boolean.TRUE.equals(problem.getArchived())) {
            throw new BusinessException(409, "Archived problems are read-only");
        }
    }

    private ProblemTestCaseAdminVO toView(TestCaseEntity entity) {
        ProblemTestCaseAdminVO view = new ProblemTestCaseAdminVO();
        view.setCaseIndex(entity.getCaseIndex());
        view.setInputData(entity.getInputData());
        view.setExpectedOutput(entity.getExpectedOutput());
        view.setSample(Boolean.TRUE.equals(entity.getSample()));
        view.setCreatedAt(entity.getCreatedAt());
        return view;
    }
}
