package com.example.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * “我的提交”分页查询DTO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "我的提交查询条件")
public class MySubmissionQueryDTO {

    @Schema(description = "页码，从1开始", example = "1")
    private Integer page = 1;

    @Schema(description = "每页条数，取值1~100", example = "20")
    private Integer pageSize = 20;

    @Schema(description = "题目公开编号精确匹配", example = "a-plus-b")
    private String problemId;

    @Schema(description = "编程语言", example = "CPP17")
    private String language;

    @Schema(description = "判题结果", example = "ACCEPTED")
    private String verdict;
}
