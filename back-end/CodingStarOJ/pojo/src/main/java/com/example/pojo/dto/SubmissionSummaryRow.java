package com.example.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * “我的提交”列表行：只承载摘要字段，不含源码与运行输出。
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "提交摘要行")
public class SubmissionSummaryRow {

    @Schema(description = "提交ID，映射自 oj_submission.id", example = "1")
    private Long submissionId;

    @Schema(description = "题目公开编号，映射自 oj_submission.problem_key", example = "a-plus-b")
    private String problemId;

    @Schema(description = "编程语言")
    private String language;

    @Schema(description = "提交状态")
    private String status;

    @Schema(description = "判题结果")
    private String verdict;

    @Schema(description = "提交时间")
    private LocalDateTime createdAt;
}
