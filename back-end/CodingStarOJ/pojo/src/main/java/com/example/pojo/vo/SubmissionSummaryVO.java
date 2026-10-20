package com.example.pojo.vo;

import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.Verdict;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 提交摘要VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "提交摘要信息")
public class SubmissionSummaryVO {

    @Schema(description = "提交ID", example = "1")
    private Long submissionId;

    @Schema(description = "题目公开编号", example = "a-plus-b")
    private String problemId;

    @Schema(description = "编程语言")
    private Language language;

    @Schema(description = "提交状态")
    private SubmissionStatus status;

    @Schema(description = "判题结果")
    private Verdict verdict;

    @Schema(description = "提交时间")
    private LocalDateTime createdAt;
}
