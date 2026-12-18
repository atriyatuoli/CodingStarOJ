package com.example.submission.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.SubmissionCaseEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface SubmissionCaseMapper extends BaseMapper<SubmissionCaseEntity> {
    @Insert("""
            <script>
            INSERT INTO oj_submission_case
                (submission_id, case_index, status, time_ms, time_us, cpu_time_us, wall_time_us,
                 memory_kb, raw_memory_kb, memory_baseline_kb, metrics_version, message,
                 expected_output, actual_output, sample, created_at)
            VALUES
            <foreach collection="rows" item="row" separator=",">
                (#{row.submissionId}, #{row.caseIndex}, #{row.status}, #{row.timeMs}, #{row.timeUs},
                 #{row.cpuTimeUs}, #{row.wallTimeUs}, #{row.memoryKb}, #{row.rawMemoryKb},
                 #{row.memoryBaselineKb}, #{row.metricsVersion}, #{row.message}, #{row.expectedOutput},
                 #{row.actualOutput}, #{row.sample}, #{row.createdAt})
            </foreach>
            </script>
            """)
    int insertCases(@Param("rows") List<SubmissionCaseEntity> rows);
}
