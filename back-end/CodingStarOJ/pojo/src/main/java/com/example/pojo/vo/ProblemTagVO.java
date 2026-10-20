package com.example.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 题目标签VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "题目标签信息")
public class ProblemTagVO {

    @Schema(description = "标签代码", example = "array")
    private String code;

    @Schema(description = "标签分类", example = "数据结构")
    private String category;

    @Schema(description = "显示名称", example = "数组")
    private String displayName;
}
