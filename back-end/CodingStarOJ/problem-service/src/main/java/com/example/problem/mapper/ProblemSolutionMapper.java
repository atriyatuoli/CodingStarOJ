package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.ProblemSolutionEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface ProblemSolutionMapper extends BaseMapper<ProblemSolutionEntity> {

    List<ProblemSolutionEntity> lockActiveVersions(@Param("problemId") Long problemId);

    Long lockActiveId(@Param("problemId") Long problemId);
}
