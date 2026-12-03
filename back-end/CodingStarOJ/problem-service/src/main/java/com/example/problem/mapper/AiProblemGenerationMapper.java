package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.AiProblemGenerationEntity;
import org.apache.ibatis.annotations.Param;

public interface AiProblemGenerationMapper extends BaseMapper<AiProblemGenerationEntity> {
    AiProblemGenerationEntity lockById(@Param("id") String id);

}
