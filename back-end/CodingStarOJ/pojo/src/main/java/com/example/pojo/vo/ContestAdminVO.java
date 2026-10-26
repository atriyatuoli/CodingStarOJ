package com.example.pojo.vo;

import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 竞赛管理员视图VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "竞赛管理员视图信息")
public class ContestAdminVO {
    private ContestOperationVO operation;
    private boolean problemMetadataAvailable = true;

    @Schema(description = "竞赛ID", example = "1")
    private Long contestId;

    @Schema(description = "竞赛标题", example = "2024春季编程大赛")
    private String title;

    @Schema(description = "竞赛描述")
    private String description;

    @Schema(description = "计分模式")
    private ContestScoringMode scoringMode;

    @Schema(description = "竞赛状态")
    private ContestStatus status;

    @Schema(description = "竞赛阶段")
    private ContestPhase phase;

    @Schema(description = "开始时间")
    private LocalDateTime startAt;

    @Schema(description = "结束时间")
    private LocalDateTime endAt;

    @Schema(description = "报名开始时间")
    private LocalDateTime registrationStartAt;

    @Schema(description = "报名结束时间")
    private LocalDateTime registrationEndAt;

    @Schema(description = "封榜时间")
    private LocalDateTime freezeAt;

    @Schema(description = "题目是否公开（仅在ENDED/CANCELLED状态有意义）", example = "false")
    private Boolean problemsPublic;

    @Schema(description = "创建者ID", example = "1")
    private Long createdBy;

    @Schema(description = "创建时间")
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    private LocalDateTime updatedAt;

    @Schema(description = "报名人数", example = "150")
    private int registrationCount;

    @Schema(description = "竞赛题目列表")
    private List<ContestProblemVO> problems = new ArrayList<>();
}
