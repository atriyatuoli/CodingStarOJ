package com.example.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 排行榜题目VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "排行榜题目信息")
public class LeaderboardProblemVO {

    @Schema(description = "题目ID", example = "1")
    private Long problemId;

    @Schema(description = "题目标识", example = "A")
    private String problemKey;

    @Schema(description = "题目标题", example = "两数之和")
    private String title;

    @Schema(description = "题目序号", example = "1")
    private Integer orderIndex;

    @Schema(description = "题目分数", example = "100")
    private Integer score;
}
