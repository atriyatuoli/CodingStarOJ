package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.AiGenerationCallEntity;
import org.apache.ibatis.annotations.Param;

public interface AiGenerationCallMapper extends BaseMapper<AiGenerationCallEntity> {

    String latestGenerationResponse(@Param("generationId") String generationId);
}
