package com.example.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;

/**
 * 保存AI测试输入草稿DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "保存AI测试输入草稿请求")
public class SaveAiTestInputDraftDTO {

    @Schema(description = "候选ID列表", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "候选ID列表不能为空")
    private List<String> candidateIds;
}
