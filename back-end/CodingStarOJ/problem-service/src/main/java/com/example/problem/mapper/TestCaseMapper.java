package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.TestCaseEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface TestCaseMapper extends BaseMapper<TestCaseEntity> {
    Integer maxCaseIndex(@Param("problemId") Long problemId);

    List<TestCaseEntity> lockEvaluationCases(@Param("problemId") Long problemId);

    Long lockHiddenId(@Param("problemId") Long problemId);
}
