package com.example.pojo.dto;

import com.example.pojo.enums.ProblemDifficulty;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 题目列表查询DTO
 * 使用record实现不可变数据类
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Schema(description = "题目列表查询条件")
public record ProblemListQuery(
        @Schema(description = "关键词搜索", example = "两数")
        String keyword,

        @Schema(description = "难度筛选")
        ProblemDifficulty difficulty,

        @Schema(description = "标签代码筛选")
        List<String> tagCodes,

        @Schema(description = "是否只显示收藏", example = "false")
        boolean favoriteOnly,

        @Schema(description = "是否只显示已解决", example = "false")
        boolean solvedOnly
) {
    /**
     * 创建空查询对象
     */
    public static ProblemListQuery empty() {
        return new ProblemListQuery("", null, List.of(), false, false);
    }

    /**
     * 判断查询条件是否为空
     */
    public boolean isEmpty() {
        return (keyword == null || keyword.isBlank())
                && difficulty == null
                && (tagCodes == null || tagCodes.isEmpty())
                && !favoriteOnly
                && !solvedOnly;
    }
}
