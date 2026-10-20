package com.example.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 题目管理员视图VO
 * 继承自 ProblemDetailVO，增加管理员专属字段
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "题目管理员视图信息")
public class ProblemAdminVO extends ProblemDetailVO {

    @Schema(description = "创建时间")
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    private LocalDateTime updatedAt;
}
