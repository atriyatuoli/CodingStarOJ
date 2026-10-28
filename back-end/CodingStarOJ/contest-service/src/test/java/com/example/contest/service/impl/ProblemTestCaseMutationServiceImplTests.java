package com.example.contest.service.impl;

import com.example.problem.service.impl.ProblemTestCaseMutationServiceImpl;

import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.vo.ProblemTestCaseAdminVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ReferenceSolutionService;
import com.example.problem.service.TestCaseIndexAllocator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProblemTestCaseMutationServiceImplTests {
    private ProblemMapper problemMapper;
    private TestCaseMapper testCaseMapper;
    private ReferenceSolutionService referenceSolutionService;
    private TestCaseIndexAllocator allocator;
    private ContestVisibilityService contestVisibilityService;
    private ProblemTestCaseMutationServiceImpl service;
    private ProblemEntity problem;
    private com.example.problem.domain.change.ProblemEvaluationChanges changes;

    @BeforeEach
    void setUp() {
        problemMapper = mock(ProblemMapper.class);
        testCaseMapper = mock(TestCaseMapper.class);
        referenceSolutionService = mock(ReferenceSolutionService.class);
        allocator = mock(TestCaseIndexAllocator.class);
        contestVisibilityService = mock(ContestVisibilityService.class);
        changes=mock(com.example.problem.domain.change.ProblemEvaluationChanges.class);
        when(changes.request(any(),org.mockito.ArgumentMatchers.anyString(),any(),any())).thenReturn(
                new com.example.problem.domain.change.ProblemEvaluationChanges.Request("00000000-0000-0000-0000-000000000017","a".repeat(64)));
        when(changes.remember(any(),any())).thenAnswer(call -> call.getArgument(1));
        service = new ProblemTestCaseMutationServiceImpl(
                problemMapper, testCaseMapper, referenceSolutionService, allocator, contestVisibilityService,
                changes
        );
        problem = new ProblemEntity();
        problem.setId(7L);
        problem.setProblemKey("a-plus-b");
        problem.setArchived(false);
        problem.setNextCaseIndex(4);
        when(problemMapper.lockById(7L)).thenReturn(7L);
        when(problemMapper.selectById(7L)).thenReturn(problem);
        when(referenceSolutionService.activeSolutionFingerprint(7L)).thenReturn("fp");
        when(testCaseMapper.selectList(any())).thenReturn(List.of());
    }

    @Test
    void createsAHiddenCaseWithTheAllocatorIndex() {
        when(allocator.allocate(7L, 1)).thenReturn(List.of(4));
        ProblemTestCaseAdminVO result = service.create(problem, "4 5\n", "9\n", "fp");

        assertThat(result.getCaseIndex()).isEqualTo(4);
        assertThat(result.isSample()).isFalse();
        verify(allocator).allocate(7L, 1);
        verify(testCaseMapper,never()).insert(any(TestCaseEntity.class));
        verify(changes).stageCases(org.mockito.ArgumentMatchers.eq(problem),org.mockito.ArgumentMatchers.eq("CREATE_CASE"),
                org.mockito.ArgumentMatchers.argThat(rows -> rows.size()==1 && rows.getFirst().getCaseIndex()==4),
                any(com.example.problem.domain.change.ProblemEvaluationChanges.Request.class));
    }

    @Test
    void staleReferenceFingerprintDoesNotWrite() {
        when(referenceSolutionService.activeSolutionFingerprint(7L)).thenReturn("new-fp");

        assertThatThrownBy(() -> service.create(problem, "4 5\n", "9\n", "old-fp"))
                .isInstanceOf(com.example.common.exception.BusinessException.class)
                .satisfies(ex -> assertThat(((com.example.common.exception.BusinessException) ex).getCode()).isEqualTo(409));

        verify(allocator, never()).allocate(anyLong(), anyInt());
        verify(testCaseMapper, never()).insert(any(TestCaseEntity.class));
    }

    @Test
    void updateKeepsTheExistingCaseIndexAndCreatedAt() {
        TestCaseEntity existing = caseEntity(4, false);
        when(testCaseMapper.selectOne(any())).thenReturn(existing);
        when(testCaseMapper.selectList(any())).thenReturn(List.of(existing));

        ProblemTestCaseAdminVO result = service.update(problem, 4, "7 8\n", "15\n", "fp");

        assertThat(result.getCaseIndex()).isEqualTo(4);
        verify(testCaseMapper,never()).updateById(existing);
        verify(changes).stageCases(org.mockito.ArgumentMatchers.eq(problem),org.mockito.ArgumentMatchers.eq("UPDATE_CASE"),
                org.mockito.ArgumentMatchers.argThat(rows -> rows.size()==1 && rows.getFirst().getCaseIndex()==4),
                any(com.example.problem.domain.change.ProblemEvaluationChanges.Request.class));
        assertThat(existing.getInputData()).isEqualTo("7 8\n");
        assertThat(existing.getExpectedOutput()).isEqualTo("15\n");
        assertThat(existing.getCreatedAt()).isNotNull();
    }

    @Test
    void deleteDoesNotAllocateOrTouchOtherRows() {
        when(testCaseMapper.selectOne(any())).thenReturn(caseEntity(4, false));

        service.delete(problem, 4);

        verify(testCaseMapper,never()).deleteById(4L);
        verify(changes).stageCases(org.mockito.ArgumentMatchers.eq(problem),org.mockito.ArgumentMatchers.eq("DELETE_CASE"),
                org.mockito.ArgumentMatchers.argThat(List::isEmpty),any(com.example.problem.domain.change.ProblemEvaluationChanges.Request.class));
        verify(allocator, never()).allocate(anyLong(), anyInt());
        verify(testCaseMapper, never()).updateById(any(TestCaseEntity.class));
    }

    @Test
    void sampleCannotBeDeleted() {
        when(testCaseMapper.selectOne(any())).thenReturn(caseEntity(1, true));

        assertThatThrownBy(() -> service.delete(problem, 1))
                .isInstanceOf(com.example.common.exception.BusinessException.class)
                .satisfies(ex -> assertThat(((com.example.common.exception.BusinessException) ex).getCode()).isEqualTo(409));

        verify(testCaseMapper, never()).deleteById(anyLong());
    }

    private TestCaseEntity caseEntity(int index, boolean sample) {
        TestCaseEntity entity = new TestCaseEntity();
        entity.setId((long) index);
        entity.setProblemId(7L);
        entity.setCaseIndex(index);
        entity.setInputData(index + " input\n");
        entity.setExpectedOutput(index + " output\n");
        entity.setSample(sample);
        entity.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        return entity;
    }
}
