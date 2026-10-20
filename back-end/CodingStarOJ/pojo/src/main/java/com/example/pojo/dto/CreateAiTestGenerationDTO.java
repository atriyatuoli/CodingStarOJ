package com.example.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 创建AI测试用例生成DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "创建AI测试用例生成请求")
public class CreateAiTestGenerationDTO {

    @Schema(description = "生成数量", example = "10")
    @Min(value = 1, message = "生成数量至少为1")
    @Max(value = 20, message = "生成数量最多为20")
    private Integer caseCount;

    @Schema(description = "生成策略", example = "COMPREHENSIVE")
    private String strategy;

    @Schema(description = "测试类别列表", example = "[\"BOUNDARY\", \"EDGE_CASE\"]")
    private List<String> categories;

    @Schema(description = "是否避免与已有用例重复", example = "true")
    private Boolean avoidExistingCases;

    @Schema(description = "随机种子（用于可重现生成）", example = "12345")
    private Long seed;

    @Schema(description = "附加要求")
    @Size(max = 1000, message = "附加要求长度不能超过1000")
    private String additionalRequirements;
}
