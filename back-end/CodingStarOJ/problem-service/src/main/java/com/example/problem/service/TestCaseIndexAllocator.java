package com.example.problem.service;

import java.util.List;

public interface TestCaseIndexAllocator {
    List<Integer> allocate(Long problemId, int count);
}
