package com.example.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 保存测试用例DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "保存测试用例请求")
public class SaveProblemTestCaseDTO {
    private String operationId;

    @Schema(description = "测试用例输入数据", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "测试用例输入不能为空")
    private String inputData;
}
