package com.example.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 保存竞赛DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "保存竞赛请求")
public class SaveContestDTO {
    @Schema(description = "可选幂等操作标识，重试同一请求时复用")
    private String operationId;

    @Schema(description = "竞赛标题", example = "2024春季编程大赛", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "竞赛标题不能为空")
    @Size(max = 255, message = "竞赛标题长度不能超过255")
    private String title;

    @Schema(description = "竞赛描述")
    @Size(max = 10000, message = "竞赛描述长度不能超过10000")
    private String description;

    @Schema(description = "计分模式", example = "ACM")
    private String scoringMode;

    @Schema(description = "开始时间", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "开始时间不能为空")
    private LocalDateTime startAt;

    @Schema(description = "结束时间", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "结束时间不能为空")
    private LocalDateTime endAt;

    @Schema(description = "报名开始时间")
    private LocalDateTime registrationStartAt;

    @Schema(description = "报名结束时间")
    private LocalDateTime registrationEndAt;

    @Schema(description = "封榜时间（本期只读写，不产生封榜行为）")
    private LocalDateTime freezeAt;

    @Schema(description = "题目是否公开（null表示保持原值，false为新竞赛的默认值）")
    private Boolean problemsPublic;

    @Schema(description = "竞赛题目列表")
    private List<ContestProblemInputDTO> problems = new ArrayList<>();
}
