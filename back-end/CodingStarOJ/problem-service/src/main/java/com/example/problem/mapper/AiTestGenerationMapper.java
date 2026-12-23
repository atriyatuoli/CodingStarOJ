package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.AiTestGenerationEntity;
import org.apache.ibatis.annotations.Param;

public interface AiTestGenerationMapper extends BaseMapper<AiTestGenerationEntity> {

    String latestInputSpec(@Param("problemId") Long problemId, @Param("versionHash") String versionHash);
}
