package com.example.pojo.vo;

import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemStatementFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 题目详情VO
 * 继承自ProblemSummaryVO，添加详细信息
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "题目详细信息")
public class ProblemDetailVO extends ProblemSummaryVO {

    private Map<Language, ExecutionLimits> languageLimits;

    @Schema(description = "题目描述格式")
    private ProblemStatementFormat statementFormat;

    @Schema(description = "题目描述内容")
    private String statementContent;

    @Schema(description = "题目描述")
    private String description;

    @Schema(description = "输入说明")
    private String inputDescription;

    @Schema(description = "输出说明")
    private String outputDescription;

    @Schema(description = "示例输入")
    private String sampleInput;

    @Schema(description = "示例输出")
    private String sampleOutput;

    @Schema(description = "约束条件")
    private String constraints;

    @Schema(description = "是否已归档", example = "false")
    private Boolean archived;

    @Schema(description = "示例列表")
    private List<ProblemSampleVO> samples = new ArrayList<>();

    /**
     * 设置示例列表，null值转为空列表
     *
     * @param samples 示例列表
     */
    public void setSamples(List<ProblemSampleVO> samples) {
        this.samples = samples == null ? new ArrayList<>() : samples;
    }
}
