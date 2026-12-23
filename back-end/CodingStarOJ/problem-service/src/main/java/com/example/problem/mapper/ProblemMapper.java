package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.ProblemEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface ProblemMapper extends BaseMapper<ProblemEntity> {
    Long lockById(@Param("id") Long id);

    List<ProblemEntity> selectPublished(@Param("keyword") String keyword,
                                        @Param("difficulty") String difficulty);

    ProblemEntity lockByKey(@Param("problemKey") String problemKey);

    ProblemEntity lockDetailsById(@Param("id") Long id);
}
