package com.example.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;

/**
 * 提升AI测试输入为正式用例DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "提升AI测试输入为正式用例请求")
public class PromoteAiTestInputDTO {
    private String operationId;

    @Schema(description = "候选ID列表", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "候选ID列表不能为空")
    private List<String> candidateIds;

    @Schema(description = "确认已审核", example = "true")
    private Boolean confirmReviewed;
}
