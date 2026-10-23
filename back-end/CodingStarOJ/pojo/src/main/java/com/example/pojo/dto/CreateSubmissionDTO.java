package com.example.pojo.dto;

import com.example.pojo.enums.Language;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 创建提交DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "创建提交请求")
public class CreateSubmissionDTO {

    @Schema(description = "题目ID", example = "two-sum", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "题目ID不能为空")
    private String problemId;

    @Schema(description = "编程语言", example = "JAVA21", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "编程语言不能为空")
    private Language language;

    @Schema(description = "源代码", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "源代码不能为空")
    @Size(max = 65536, message = "源代码长度不能超过65536字节")
    private String sourceCode;

    @Schema(description = "所属竞赛ID（为空表示来自公开题库）", example = "1")
    private Long contestId;

    @Schema(description = "同一用户重试时复用的请求标识；相同标识不得更改请求内容")
    private String idempotencyKey;
}
