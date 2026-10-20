package com.example.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 竞赛题目输入DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "竞赛题目输入")
public class ContestProblemInputDTO {

    @Schema(description = "题目标识", example = "two-sum", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "题目标识不能为空")
    private String problemKey;

    @Schema(description = "题目分数（ICPC模式下忽略）", example = "100")
    private Integer score;
}
