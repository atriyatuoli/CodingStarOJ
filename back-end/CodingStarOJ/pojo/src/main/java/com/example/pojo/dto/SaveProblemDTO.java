package com.example.pojo.dto;

import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemStatementFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import lombok.Data;

import java.util.List;

/**
 * 保存题目DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "保存题目请求")
public class SaveProblemDTO {

    @Schema(description = "题目唯一标识", example = "two-sum")
    @Size(max = 64, message = "题目标识长度不能超过64")
    private String problemKey;

    @Schema(description = "题目描述格式")
    private ProblemStatementFormat statementFormat;

    @Schema(description = "题目描述内容")
    @Size(max = 300000, message = "题目描述不能超过300000字节")
    private String statementContent;

    @Schema(description = "题目标题", example = "两数之和", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "题目标题不能为空")
    @Size(max = 255, message = "题目标题长度不能超过255")
    private String title;

    @Schema(description = "题目描述")
    @Size(max = 100000, message = "题目描述长度不能超过100000")
    private String description;

    @Schema(description = "输入说明")
    @Size(max = 100000, message = "输入说明长度不能超过100000")
    private String inputDescription;

    @Schema(description = "输出说明")
    @Size(max = 100000, message = "输出说明长度不能超过100000")
    private String outputDescription;

    @Schema(description = "示例输入")
    @Size(max = 100000, message = "示例输入长度不能超过100000")
    private String sampleInput;

    @Schema(description = "示例输出")
    @Size(max = 100000, message = "示例输出长度不能超过100000")
    private String sampleOutput;

    @Schema(description = "约束条件")
    @Size(max = 100000, message = "约束条件长度不能超过100000")
    private String constraints;

    @Schema(description = "时间限制(毫秒)", example = "1000", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "时间限制不能为空")
    @Min(value = 100, message = "时间限制至少100毫秒")
    @Max(value = 60000, message = "时间限制最多60000毫秒")
    private Long timeLimitMs;

    @Schema(description = "内存限制(MB)", example = "256", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "内存限制不能为空")
    @Min(value = 16, message = "内存限制至少16MB")
    @Max(value = 2048, message = "内存限制最多2048MB")
    private Long memoryLimitMb;

    @Schema(description = "支持的编程语言")
    private List<Language> supportedLanguages;
}
