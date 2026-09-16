package com.example.server.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.server.mapper.TestCaseMapper;
import com.example.server.service.ProblemService;
import com.example.server.service.ProblemTestCaseMutationService;
import com.example.server.service.ProblemTestCaseService;
import com.example.server.service.ReferenceSolutionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ProblemTestCaseServiceImpl implements ProblemTestCaseService {
    private final ProblemService problemService;
    private final TestCaseMapper testCaseMapper;
    private final ReferenceSolutionService referenceSolutionService;
    private final ProblemTestCaseMutationService mutationService;
    private final AiGenerationProperties aiGenerationProperties;

    @Override
    public List<ProblemTestCaseAdminVO> list(String problemKey) {
        ProblemEntity problem = problemService.getProblemEntityIncludingArchived(problemKey);
        return problemService.listTestCases(problem.getId()).stream().map(this::toView).toList();
    }

    @Override
    public ProblemTestCaseAdminVO create(String problemKey, SaveProblemTestCaseDTO request) {
        ProblemEntity problem = problemService.getProblemEntityIncludingArchived(problemKey);
        ensureWritable(problem);
        ValidatedPayload payload = validatePayload(request);
        ensureNoDuplicate(problem.getId(), payload.inputData(), null);
        ReferenceSolutionService.GeneratedExpectedOutput generated =
                referenceSolutionService.generateExpectedOutput(problem, payload.inputData());
        requireGenerated(generated);
        return mutationService.create(problem, payload.inputData(), generated.expectedOutput(),
                generated.oracleFingerprint());
    }

    @Override
    public ProblemTestCaseAdminVO update(String problemKey, int caseIndex, SaveProblemTestCaseDTO request) {
        ensurePositiveIndex(caseIndex);
        ProblemEntity problem = problemService.getProblemEntityIncludingArchived(problemKey);
        ensureWritable(problem);
        TestCaseEntity existing = findCase(problem.getId(), caseIndex);
        if (Boolean.TRUE.equals(existing.getSample())) {
            throw new BusinessException(409, "Sample test cases are managed by the problem sample");
        }
        ValidatedPayload payload = validatePayload(request);
        ensureNoDuplicate(problem.getId(), payload.inputData(), caseIndex);
        ReferenceSolutionService.GeneratedExpectedOutput generated =
                referenceSolutionService.generateExpectedOutput(problem, payload.inputData());
        requireGenerated(generated);
        return mutationService.update(problem, caseIndex, payload.inputData(), generated.expectedOutput(),
                generated.oracleFingerprint());
    }

    @Override
    public void delete(String problemKey, int caseIndex) {
        ensurePositiveIndex(caseIndex);
        ProblemEntity problem = problemService.getProblemEntityIncludingArchived(problemKey);
        ensureWritable(problem);
        TestCaseEntity existing = findCase(problem.getId(), caseIndex);
        if (Boolean.TRUE.equals(existing.getSample())) {
            throw new BusinessException(409, "Sample test cases are managed by the problem sample");
        }
        mutationService.delete(problem, caseIndex);
    }

    private ValidatedPayload validatePayload(SaveProblemTestCaseDTO request) {
        if (request == null) throw new BusinessException(400, "request body is required");
        if (request.getInputData() == null) throw new BusinessException(400, "inputData is required");
        String input = TestCaseInputNormalizer.normalizeLineEndings(request.getInputData());
        if (TestCaseInputNormalizer.utf8Length(input) > aiGenerationProperties.getMaxInputBytes()) {
            throw new BusinessException(400, "inputData is too long");
        }
        return new ValidatedPayload(input);
    }

    private void ensureNoDuplicate(Long problemId, String inputData, Integer excludedCaseIndex) {
        String canonical = TestCaseInputNormalizer.canonicalizeForDuplicateCheck(inputData);
        boolean duplicate = problemService.listTestCases(problemId).stream()
                .filter(item -> excludedCaseIndex == null || !excludedCaseIndex.equals(item.getCaseIndex()))
                .map(TestCaseEntity::getInputData)
                .map(TestCaseInputNormalizer::canonicalizeForDuplicateCheck)
                .anyMatch(canonical::equals);
        if (duplicate) throw new BusinessException(409, "Test input duplicates an existing judge case");
    }

    private TestCaseEntity findCase(Long problemId, int caseIndex) {
        TestCaseEntity result = testCaseMapper.selectOne(Wrappers.<TestCaseEntity>lambdaQuery()
                .eq(TestCaseEntity::getProblemId, problemId)
                .eq(TestCaseEntity::getCaseIndex, caseIndex));
        if (result == null) throw new BusinessException(404, "Test case not found");
        return result;
    }

    private void ensurePositiveIndex(int caseIndex) {
        if (caseIndex <= 0) throw new BusinessException(400, "caseIndex must be positive");
    }

    private void ensureWritable(ProblemEntity problem) {
        if (Boolean.TRUE.equals(problem.getArchived())) {
            throw new BusinessException(409, "Archived problems are read-only");
        }
    }

    private void requireGenerated(ReferenceSolutionService.GeneratedExpectedOutput generated) {
        if (generated.ready()) return;
        if ("SOLUTION_FAILED".equals(generated.status())
                && "No active reference solution is configured".equals(generated.detail())) {
            throw new BusinessException(409, generated.detail());
        }
        throw new BusinessException(422, generated.detail() == null
                ? "Reference solution failed to generate expected output" : generated.detail());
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

    private record ValidatedPayload(String inputData) {
    }
}
