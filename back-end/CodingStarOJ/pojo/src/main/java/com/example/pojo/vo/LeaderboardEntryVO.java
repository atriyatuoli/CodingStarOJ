package com.example.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 排行榜条目VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "排行榜单个参赛者条目（匿名化）")
public class LeaderboardEntryVO {

    @Schema(description = "行标识符（不透明，竞赛范围内稳定）")
    private String rowToken;

    @Schema(description = "排名", example = "1")
    private int rank;

    @Schema(description = "昵称", example = "学生")
    private String nickname;

    @Schema(description = "解决题目数", example = "5")
    private int solvedCount;

    @Schema(description = "总分", example = "500")
    private int totalScore;

    @Schema(description = "罚时（秒）", example = "1200")
    private long penaltySeconds;

    @Schema(description = "每道题目的提交情况")
    private List<LeaderboardCellVO> cells = new ArrayList<>();
}
