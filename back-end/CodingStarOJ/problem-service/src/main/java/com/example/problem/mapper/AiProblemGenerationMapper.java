package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.AiProblemGenerationEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface AiProblemGenerationMapper extends BaseMapper<AiProblemGenerationEntity> {
    AiProblemGenerationEntity lockById(@Param("id") String id);

    List<AiProblemGenerationEntity> selectOwnedSummaries(@Param("userId") Long userId, @Param("limit") int limit,
                                                        @Param("offset") long offset);

    List<AiProblemGenerationEntity> selectPublishedCandidates(@Param("problemId") Long problemId,
                                                            @Param("problemKey") String problemKey);
}
