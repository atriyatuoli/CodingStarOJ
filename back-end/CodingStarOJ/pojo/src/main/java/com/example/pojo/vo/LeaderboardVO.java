package com.example.pojo.vo;

import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 排行榜VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "排行榜信息")
public class LeaderboardVO {

    @Schema(description = "竞赛ID", example = "1")
    private Long contestId;

    @Schema(description = "竞赛标题", example = "2024春季编程大赛")
    private String contestTitle;

    @Schema(description = "计分模式")
    private ContestScoringMode scoringMode;

    @Schema(description = "竞赛阶段")
    private ContestPhase phase;

    @Schema(description = "开始时间")
    private LocalDateTime startAt;

    @Schema(description = "结束时间")
    private LocalDateTime endAt;

    @Schema(description = "当前页码", example = "1")
    private int page;

    @Schema(description = "每页大小", example = "50")
    private int pageSize;

    @Schema(description = "总参赛人数", example = "120")
    private int totalParticipants;

    @Schema(description = "总页数", example = "3")
    private int totalPages;

    @Schema(description = "排行榜是否稳定（所有提交已完成判题）", example = "true")
    private boolean stable;
    @Schema(description = "评测变更是否仍在交接同步")
    private boolean synchronizing;
    private LeaderboardSyncVO sync;

    @Schema(description = "矩阵类型（FULL=完整显示题目；PLACEHOLDER=占位符）", example = "FULL")
    private String matrixKind;

    @Schema(description = "题目列表")
    private List<LeaderboardProblemVO> problems = new ArrayList<>();

    @Schema(description = "排行榜条目列表")
    private List<LeaderboardEntryVO> entries = new ArrayList<>();
}
