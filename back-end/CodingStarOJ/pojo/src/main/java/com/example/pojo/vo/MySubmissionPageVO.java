package com.example.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * “我的提交”分页VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "我的提交分页结果")
public class MySubmissionPageVO {

    @Schema(description = "当前页摘要列表")
    private List<SubmissionSummaryVO> items = new ArrayList<>();

    @Schema(description = "当前页码", example = "1")
    private int page;

    @Schema(description = "每页条数", example = "20")
    private int pageSize;

    @Schema(description = "符合条件的总记录数", example = "128")
    private long total;

    @Schema(description = "总页数，无数据时为0", example = "7")
    private int totalPages;
}
