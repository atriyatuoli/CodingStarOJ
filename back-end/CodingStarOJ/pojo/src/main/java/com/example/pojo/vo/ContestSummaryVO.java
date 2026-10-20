package com.example.pojo.vo;

import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.enums.ContestStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 竞赛摘要VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "竞赛摘要信息")
public class ContestSummaryVO {

    @Schema(description = "竞赛ID", example = "1")
    private Long contestId;

    @Schema(description = "竞赛标题", example = "2024春季编程大赛")
    private String title;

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

    @Schema(description = "是否已报名", example = "false")
    private boolean registered;

    @Schema(description = "报名是否开放", example = "true")
    private boolean registrationOpen;
}
