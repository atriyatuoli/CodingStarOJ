package com.example.contest.service.impl;

import com.example.problem.service.impl.TestCaseIndexAllocatorImpl;

import com.example.pojo.entity.ProblemEntity;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.TestCaseMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestCaseIndexAllocatorTests {
    private ProblemMapper problemMapper;
    private TestCaseMapper testCaseMapper;
    private TestCaseIndexAllocatorImpl allocator;
    private ProblemEntity problem;

    @BeforeEach
    void setUp() {
        problemMapper = mock(ProblemMapper.class);
        testCaseMapper = mock(TestCaseMapper.class);
        allocator = new TestCaseIndexAllocatorImpl(problemMapper, testCaseMapper);
        problem = new ProblemEntity();
        problem.setId(7L);
        problem.setNextCaseIndex(4);
        when(problemMapper.lockById(7L)).thenReturn(7L);
        when(problemMapper.selectById(7L)).thenReturn(problem);
    }

    @Test
    void allocatesFromPersistedHighWaterMark() {
        when(testCaseMapper.maxCaseIndex(7L)).thenReturn(3);

        assertThat(allocator.allocate(7L, 1)).containsExactly(4);
        assertThat(problem.getNextCaseIndex()).isEqualTo(5);
        verify(problemMapper).updateById(problem);
    }

    @Test
    void repairsAStaleSequenceAboveExistingRowsWithoutReusingAnIndex() {
        problem.setNextCaseIndex(1);
        when(testCaseMapper.maxCaseIndex(7L)).thenReturn(7);

        assertThat(allocator.allocate(7L, 2)).containsExactly(8, 9);
        assertThat(problem.getNextCaseIndex()).isEqualTo(10);
    }

    @Test
    void reservesAContiguousRangeForPromotion() {
        when(testCaseMapper.maxCaseIndex(7L)).thenReturn(3);

        assertThat(allocator.allocate(7L, 3)).containsExactly(4, 5, 6);
        assertThat(problem.getNextCaseIndex()).isEqualTo(7);
    }

    @Test
    void locksBeforeReadingTheSequence() {
        when(testCaseMapper.maxCaseIndex(7L)).thenReturn(3);

        allocator.allocate(7L, 1);

        var order = org.mockito.Mockito.inOrder(problemMapper, testCaseMapper);
        order.verify(problemMapper).lockById(7L);
        order.verify(problemMapper).selectById(7L);
        order.verify(testCaseMapper).maxCaseIndex(7L);
    }
}
