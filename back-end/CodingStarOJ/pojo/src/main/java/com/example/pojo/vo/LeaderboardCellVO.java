package com.example.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 排行榜单元格VO
 * 一个参赛者在一道题目上的状态
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "排行榜单元格信息（用户在某道题的状态）")
public class LeaderboardCellVO {

    @Schema(description = "题目ID", example = "1")
    private Long problemId;

    @Schema(description = "结果状态（SOLVED/WRONG_ATTEMPTS/NOT_SUBMITTED/JUDGE_FAILED）", example = "SOLVED")
    private String result;

    @Schema(description = "是否已通过", example = "true")
    private boolean solved;

    @Schema(description = "得分", example = "100")
    private Integer score;

    @Schema(description = "解题时间（从竞赛开始计算，分钟）", example = "30")
    private Integer solveTimeMinutes;

    @Schema(description = "错误尝试次数（ICPC模式）", example = "2")
    private int wrongAttempts;

    @Schema(description = "最后得分时间（IOI模式）")
    private LocalDateTime lastScoreAt;

    @Schema(description = "是否仍在判题中", example = "false")
    private boolean pending;
}
