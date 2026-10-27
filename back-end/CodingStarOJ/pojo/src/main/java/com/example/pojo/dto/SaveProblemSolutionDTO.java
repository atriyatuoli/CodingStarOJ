package com.example.pojo.dto;

import com.example.pojo.enums.Language;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 保存题目参考解答DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "保存题目参考解答请求")
public class SaveProblemSolutionDTO {
    private String operationId;

    @Schema(description = "编程语言", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "编程语言不能为空")
    private Language language;

    @Schema(description = "源代码", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "源代码不能为空")
    private String sourceCode;
}
