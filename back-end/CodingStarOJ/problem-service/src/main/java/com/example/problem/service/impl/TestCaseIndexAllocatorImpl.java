package com.example.problem.service.impl;

import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ProblemEntity;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.TestCaseIndexAllocator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
@RequiredArgsConstructor
public class TestCaseIndexAllocatorImpl implements TestCaseIndexAllocator {
    private final ProblemMapper problemMapper;
    private final TestCaseMapper testCaseMapper;

    /**
     * Must be called from the caller's transaction. The problem row lock serializes
     * manual additions, AI promotion and sample repair for the same problem.
     */
    @Override
    public List<Integer> allocate(Long problemId, int count) {
        if (problemId == null) throw new BusinessException(400, "problemId is required");
        if (count <= 0) throw new BusinessException(400, "count must be positive");

        Long lockedId = problemMapper.lockById(problemId);
        if (lockedId == null) throw new BusinessException(404, "Problem not found");
        ProblemEntity problem = problemMapper.selectById(problemId);
        if (problem == null) throw new BusinessException(404, "Problem not found");

        Integer persistedMax = testCaseMapper.maxCaseIndex(problemId);
        int maxCaseIndex = persistedMax == null ? 0 : persistedMax;
        long floor = (long) maxCaseIndex + 1L;
        long persisted = problem.getNextCaseIndex() == null ? 1L : problem.getNextCaseIndex();
        long start = Math.max(1L, Math.max(floor, persisted));
        long next = start + count;
        if (next > Integer.MAX_VALUE) throw new BusinessException(409, "Test case index limit reached");

        problem.setNextCaseIndex((int) next);
        problemMapper.updateById(problem);

        List<Integer> indexes = new ArrayList<>(count);
        for (long index = start; index < next; index++) indexes.add((int) index);
        return indexes;
    }
}
