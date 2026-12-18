package com.example.contest.service.impl;

import com.example.problem.service.impl.ProblemTestCaseServiceImpl;

import com.example.common.exception.BusinessException;
import com.example.common.properties.AiGenerationProperties;
import com.example.pojo.dto.SaveProblemTestCaseDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ProblemService;
import com.example.problem.service.ProblemTestCaseMutationService;
import com.example.problem.service.ReferenceSolutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProblemTestCaseServiceImplTests {
    private ProblemService problemService;
    private TestCaseMapper testCaseMapper;
    private ReferenceSolutionService referenceSolutionService;
    private ProblemTestCaseMutationService mutationService;
    private ProblemTestCaseServiceImpl service;
    private ProblemEntity problem;
    private TestCaseEntity sample;

    @BeforeEach
    void setUp() {
        problemService = mock(ProblemService.class);
        testCaseMapper = mock(TestCaseMapper.class);
        referenceSolutionService = mock(ReferenceSolutionService.class);
        mutationService = mock(ProblemTestCaseMutationService.class);
        AiGenerationProperties aiProperties = new AiGenerationProperties();
        service = new ProblemTestCaseServiceImpl(
                problemService, testCaseMapper, referenceSolutionService, mutationService, aiProperties,
                mock(com.example.problem.domain.change.ProblemEvaluationChanges.class)
        );

        problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setArchived(false);
        sample = testCase(1, true, "1 2\n", "3\n");
        when(problemService.getProblemEntityIncludingArchived("a-plus-b")).thenReturn(problem);
        when(problemService.listTestCases(7L)).thenReturn(List.of(sample));
    }

    @Test
    void listsCompleteTeacherDataInTheServiceOrder() {
        TestCaseEntity hidden = testCase(4, false, "4 5\n", "9\n");
        hidden.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        when(problemService.listTestCases(7L)).thenReturn(List.of(sample, hidden));

        List<ProblemTestCaseAdminVO> result = service.list("a-plus-b");

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getCaseIndex()).isEqualTo(1);
        assertThat(result.get(0).isSample()).isTrue();
        assertThat(result.get(1).getInputData()).isEqualTo("4 5\n");
        assertThat(result.get(1).getExpectedOutput()).isEqualTo("9\n");
    }

    @Test
    void teacherCanSaveTheExpectedOutputBeforeAnyReferenceSolutionExists() {
        var request = request("4 5\n");
        request.setExpectedOutput("9\n");
        when(referenceSolutionService.activeSolutionFingerprint(7L)).thenReturn("");
        var created = new ProblemTestCaseAdminVO();
        created.setExpectedOutput("9\n");
        when(mutationService.create(problem, "4 5\n", "9\n", "", null, true)).thenReturn(created);

        assertThat(service.create("a-plus-b", request).getExpectedOutput()).isEqualTo("9\n");
        verify(referenceSolutionService, never()).generateExpectedOutput(any(), any());
    }

    @Test
    void createsByGeneratingExpectedOutputFromReferenceSolution() {
        when(referenceSolutionService.generateExpectedOutput(eq(problem), eq("4 5\n")))
                .thenReturn(new ReferenceSolutionService.GeneratedExpectedOutput(
                        true, "9\n", "fp", "READY", "SINGLE", "ok"));
        ProblemTestCaseAdminVO created = new ProblemTestCaseAdminVO();
        created.setCaseIndex(4);
        when(mutationService.create(problem, "4 5\n", "9\n", "fp",null)).thenReturn(created);

        ProblemTestCaseAdminVO result = service.create("a-plus-b", request("4 5\n"));

        assertThat(result.getCaseIndex()).isEqualTo(4);
        verify(mutationService).create(problem, "4 5\n", "9\n", "fp",null);
    }

    @Test
    void acceptsAnEmptyFormalInput() {
        when(referenceSolutionService.generateExpectedOutput(eq(problem), eq("")))
                .thenReturn(new ReferenceSolutionService.GeneratedExpectedOutput(
                        true, "constant\n", "fp", "READY", "SINGLE", "ok"));
        ProblemTestCaseAdminVO created = new ProblemTestCaseAdminVO();
        created.setCaseIndex(4);
        when(mutationService.create(problem, "", "constant\n", "fp",null)).thenReturn(created);

        service.create("a-plus-b", request(""));

        verify(mutationService).create(problem, "", "constant\n", "fp",null);
    }

    @Test
    void rejectsAnEmptyFormalInputWhenTheSampleInputIsAlreadyEmpty() {
        sample.setInputData("");

        assertThatThrownBy(() -> service.create("a-plus-b", request("")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(referenceSolutionService, never()).generateExpectedOutput(any(), any());
    }

    @Test
    void rejectsAMissingInputDataFieldButStillAllowsAnEmptyString() {
        SaveProblemTestCaseDTO request = new SaveProblemTestCaseDTO();

        assertThatThrownBy(() -> service.create("a-plus-b", request))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));

        verify(referenceSolutionService, never()).generateExpectedOutput(any(), any());
    }

    @Test
    void rejectsDuplicateInputBeforeRunningReferenceSolution() {
        assertThatThrownBy(() -> service.create("a-plus-b", request("1 2\r\n")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(referenceSolutionService, never()).generateExpectedOutput(any(), any());
    }

    @Test
    void rejectsNoReferenceSolution() {
        when(referenceSolutionService.generateExpectedOutput(eq(problem), eq("4 5\n")))
                .thenReturn(new ReferenceSolutionService.GeneratedExpectedOutput(
                        false, null, "", "SOLUTION_FAILED", null, "No active reference solution is configured"));

        assertThatThrownBy(() -> service.create("a-plus-b", request("4 5\n")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(mutationService, never()).create(any(), any(), any(), any());
    }

    @Test
    void rejectsReferenceGenerationFailure() {
        when(referenceSolutionService.generateExpectedOutput(eq(problem), eq("4 5\n")))
                .thenReturn(new ReferenceSolutionService.GeneratedExpectedOutput(
                        false, null, "fp", "SOLUTION_FAILED", null, "Reference solution failed to run"));

        assertThatThrownBy(() -> service.create("a-plus-b", request("4 5\n")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(422));

        verify(mutationService, never()).create(any(), any(), any(), any());
    }

    @Test
    void rejectsArchivedWrites() {
        problem.setArchived(true);

        assertThatThrownBy(() -> service.create("a-plus-b", request("4 5\n")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(referenceSolutionService, never()).generateExpectedOutput(any(), any());
    }

    @Test
    void sampleCannotBeUpdatedThroughHiddenCaseCrud() {
        when(testCaseMapper.selectOne(any())).thenReturn(sample);

        assertThatThrownBy(() -> service.update("a-plus-b", 1, request("4 5\n")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(referenceSolutionService, never()).generateExpectedOutput(any(), any());
    }

    private SaveProblemTestCaseDTO request(String input) {
        SaveProblemTestCaseDTO request = new SaveProblemTestCaseDTO();
        request.setInputData(input);
        return request;
    }

    private TestCaseEntity testCase(int index, boolean isSample, String input, String output) {
        TestCaseEntity entity = new TestCaseEntity();
        entity.setId((long) index);
        entity.setProblemId(7L);
        entity.setCaseIndex(index);
        entity.setInputData(input);
        entity.setExpectedOutput(output);
        entity.setSample(isSample);
        entity.setCreatedAt(LocalDateTime.now());
        return entity;
    }
}
