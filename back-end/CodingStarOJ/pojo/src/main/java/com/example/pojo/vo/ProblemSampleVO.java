package com.example.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 题目示例VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "题目示例输入输出")
public class ProblemSampleVO {

    @Schema(description = "示例序号", example = "1")
    private Integer index;

    @Schema(description = "示例输入")
    private String inputData;

    @Schema(description = "示例输出")
    private String outputData;
}
