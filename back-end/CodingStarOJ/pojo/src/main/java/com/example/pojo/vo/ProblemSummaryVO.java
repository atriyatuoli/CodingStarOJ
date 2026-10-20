package com.example.pojo.vo;

import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemDifficulty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 题目摘要VO
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Data
@Schema(description = "题目摘要信息")
public class ProblemSummaryVO {

    @Schema(description = "题目ID", example = "two-sum")
    private String id;

    @Schema(description = "题目标题", example = "两数之和")
    private String title;

    @Schema(description = "时间限制(毫秒)", example = "1000")
    private Long timeLimitMs;

    @Schema(description = "内存限制(MB)", example = "256")
    private Long memoryLimitMb;

    @Schema(description = "支持的编程语言")
    private List<Language> supportedLanguages;

    @Schema(description = "是否有参考解答", example = "true")
    private Boolean referenceReady;

    @Schema(description = "发布状态", example = "PUBLISHED")
    private String publicationStatus;

    @Schema(description = "难度等级")
    private ProblemDifficulty difficulty;

    @Schema(description = "题目标签")
    private List<ProblemTagVO> tags;

    @Schema(description = "个人状态是否可用", example = "true")
    private Boolean personalStateAvailable;

    @Schema(description = "是否已收藏", example = "false")
    private Boolean favorite;

    @Schema(description = "是否已解决", example = "false")
    private Boolean solved;
}
