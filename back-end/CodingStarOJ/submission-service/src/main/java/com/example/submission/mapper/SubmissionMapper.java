package com.example.submission.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.dto.SubmissionSummaryRow;
import com.example.pojo.entity.SubmissionEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface SubmissionMapper extends BaseMapper<SubmissionEntity> {
    /**
     * 统计某个用户的提交记录数，可选条件与 {@link #selectMinePage} 完全一致。
     */
    long countMine(@Param("userId") Long userId,
                   @Param("problemKey") String problemKey,
                   @Param("language") String language,
                   @Param("verdict") String verdict);

    /**
     * 按 created_at DESC, id DESC 分页读取摘要字段。只选择列表需要的列，
     * 不读取源码、编译输出与运行输出。
     */
    List<SubmissionSummaryRow> selectMinePage(@Param("userId") Long userId,
                                              @Param("problemKey") String problemKey,
                                              @Param("language") String language,
                                              @Param("verdict") String verdict,
                                              @Param("limit") int limit,
                                              @Param("offset") long offset);

    SubmissionEntity lockSubmission(@Param("id") Long id);

    List<SubmissionEntity> selectRecent(@Param("userId") Long userId);

    List<SubmissionEntity> selectRejudgeBatch(@Param("contestId") Long contestId, @Param("problemId") Long problemId,
                                             @Param("cursor") long cursor, @Param("upper") long upper,
                                             @Param("limit") int limit);
}
